(ns clj-ndn.stream-test
  (:require [clojure.test :refer [deftest is testing]]
            [clj-ndn.face.stream :as stream]
            [clj-ndn.consumer :as consumer]
            [clj-ndn.segmented :as seg]
            [clj-ndn.packet :as pkt]
            [clj-ndn.name :as name]
            [clj-ndn.security :as sec]
            [clj-ndn.tlv :as tlv]
            [clj-ndn.lp :as lp])
  (:import [java.net InetAddress ServerSocket SocketTimeoutException
            StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio.channels ServerSocketChannel]))

(defn- app-handler [key-state]
  (let [signer (sec/signer key-state
                           (sec/key-name ["spike" "clj"] (:pub-bytes key-state)))]
    (fn [{:keys [name]}]
      (when (name/prefix-of? (name/from-uri "/spike/clj") name)
        (pkt/build-data {:name name
                         :meta {:freshness 60000}
                         :content "hello from clj-ndn"
                         :signer signer})))))

(defn- unix-listener [path]
  (let [l (ServerSocketChannel/open StandardProtocolFamily/UNIX)]
    (.bind l (UnixDomainSocketAddress/of path))
    l))

(deftest framing-roundtrip
  ;; two LP packets written in ONE burst must come back as two separate TLVs
  ;; (NDNd's stream framing: TLV-delimited, no length prefix)
  (let [path (str "/tmp/clj-ndn-frm-" (System/nanoTime) ".sock")
        listener (unix-listener path)
        server (future
                 (let [ch (.accept listener)]
                   (when ch
                     (let [face (stream/wrap-channel ch "unix://echo")]
                       (try
                         (let [p1 (stream/receive! face)
                               p2 (stream/receive! face)]
                           ;; echo both back in a single burst
                           (stream/send! face (tlv/cat-bytes p1 p2)))
                         (finally (stream/close! face)))))))
        face (stream/open-unix path)
        p1 (lp/wrap (pkt/encode-interest {:name (name/from-uri "/a")}))
        p2 (lp/wrap (pkt/encode-interest {:name (name/from-uri "/b")}))]
    (try
      ;; one burst of both packets
      (stream/send! face (tlv/cat-bytes p1 p2))
      (is (java.util.Arrays/equals p1 (stream/receive! face)))
      (is (java.util.Arrays/equals p2 (stream/receive! face)))
      (is (nil? (stream/receive! face)) "EOF after close")
      (finally
        (stream/close! face)
        (.close listener)
        (deref server 2000 nil)))))

(deftest unix-producer-consumer
  (let [path (str "/tmp/clj-ndn-unix-" (System/nanoTime) ".sock")
        listener (unix-listener path)
        key-state (sec/generate-key)
        server (future
                 (let [ch (.accept listener)]
                   (when ch
                     (stream/serve-channel! ch "unix://test"
                                            (app-handler key-state)))))
        face (stream/open-unix path)
        interest (pkt/encode-interest {:name (name/from-uri "/spike/clj/x")})]
    (try
      (let [{:keys [parsed]} (consumer/fetch! {:face face
                                               :interest interest
                                               :retx 1
                                               :timeout-ms 500})]
        (is (= "hello from clj-ndn" (tlv/utf8-str (:content parsed))))
        (is (= "/spike/clj/x" (name/uri (:name parsed)))))
      (finally
        (stream/close! face)
        (.close listener)
        (deref server 2000 nil)))))

(deftest tcp-producer-consumer
  (let [listener (ServerSocket. 0 16 (InetAddress/getByName "127.0.0.1"))
        port (.getLocalPort listener)
        key-state (sec/generate-key)
        server (future
                 (let [sock (.accept listener)]
                   (stream/serve-socket! sock "tcp://test"
                                        (app-handler key-state))))
        face (stream/open-tcp "127.0.0.1" port)
        interest (pkt/encode-interest {:name (name/from-uri "/spike/clj/y")})]
    (try
      (let [{:keys [parsed]} (consumer/fetch! {:face face
                                               :interest interest
                                               :retx 1
                                               :timeout-ms 500})]
        (is (= "hello from clj-ndn" (tlv/utf8-str (:content parsed)))))
      (finally
        (stream/close! face)
        (.close listener)
        (deref server 2000 nil)))))

(deftest stream-timeout
  ;; connected but silent peer: the consumer must time out
  (let [listener (ServerSocket. 0 16 (InetAddress/getByName "127.0.0.1"))
        port (.getLocalPort listener)
        server (future (let [sock (.accept listener)]
                         (.setSoTimeout sock 2000)
                         ;; drain until EOF or timeout, then close cleanly
                         (try (.readAllBytes (.getInputStream sock))
                              (catch Exception _ nil))
                         (.close sock)))
        face (stream/open-tcp "127.0.0.1" port)
        interest (pkt/encode-interest {:name (name/from-uri "/spike/clj/z")})]
    (try
      (is (thrown-with-msg? Exception #"timed out"
                            (consumer/fetch! {:face face
                                              :interest interest
                                              :retx 0
                                              :timeout-ms 300})))
      (finally
        (stream/close! face)
        (.close listener)
        (deref server 2000 nil)))))

(def seg-prefix ["spike" "seg"])
(def version "v7")
(def seg-size 40)

(defn- segment-handler [content key-state]
  (let [signer (sec/signer key-state
                           (sec/key-name seg-prefix (:pub-bytes key-state)))
        segs (mapv #(byte-array %) (partition-all seg-size (vec content)))
        final (dec (count segs))]
    (fn [{:keys [name]}]
      (when (name/prefix-of? seg-prefix name)
        (let [path (vec (drop (count seg-prefix) name))
              n (count path)
              seg-index (when (and (= n 2)
                                   (re-matches #"[0-9]+" (name/component-at path 1)))
                          (Long/parseLong (name/component-at path 1)))]
          (cond
            (<= n 1)
            (pkt/build-data {:name (name/append seg-prefix version "0")
                             :meta {:final-block-id final :freshness 60000}
                             :content (segs 0)
                             :signer signer})
            seg-index
            (pkt/build-data {:name (name/append seg-prefix version (str seg-index))
                             :meta {:final-block-id final :freshness 60000}
                             :content (segs seg-index)
                             :signer signer})
            :else nil))))))

(defn- verifier [key-state]
  (fn [parsed]
    (sec/ed25519-verify (:pub-bytes key-state)
                        (:signed-portion parsed)
                        (:sig-value parsed))))

(deftest segmented-over-tcp-stream
  (let [content (byte-array (map unchecked-byte (range 250)))
        key-state (sec/generate-key)
        handler (segment-handler content key-state)
        listener (ServerSocket. 0 16 (InetAddress/getByName "127.0.0.1"))
        port (.getLocalPort listener)
        ;; workers open one connection per segment fetch; accept until closed
        server (future
                 (try
                   (loop []
                     (let [sock (.accept listener)]
                       (future (stream/serve-socket! sock "tcp://test" handler))
                       (recur)))
                   (catch Exception _ nil)))
        face (stream/open-tcp "127.0.0.1" port)]
    (try
      (let [result (seg/segmented-fetch! {:face face
                                          :face-maker #(stream/open-tcp "127.0.0.1" port)
                                          :name (name/from-uri "/spike/seg")
                                          :verifier (verifier key-state)
                                          :retx 1
                                          :timeout-ms 500
                                          :parallel 2})]
        (is (java.util.Arrays/equals content (:content result)))
        (is (= 7 (:segments result)))
        (is (= "v7" (:version result)))
        (is (:verified result)))
      (finally
        (stream/close! face)
        (.close listener)
        (deref server 5000 nil)))))
