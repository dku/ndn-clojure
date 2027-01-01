(ns clj-ndn.producer-consumer-test
  (:require [clojure.test :refer [deftest is testing]]
            [clj-ndn.face.udp :as udp]
            [clj-ndn.producer :as producer]
            [clj-ndn.consumer :as consumer]
            [clj-ndn.lp :as lp]
            [clj-ndn.packet :as pkt]
            [clj-ndn.name :as name]
            [clj-ndn.security :as sec]
            [clj-ndn.tlv :as tlv])
  (:import [java.net DatagramSocket]))

(def test-key (delay (sec/generate-key)))

(defn- app-handler
  "Handler that answers any Interest under /spike/clj with signed Data whose
  name is the Interest name."
  [{:keys [name]}]
  (when (name/prefix-of? (name/from-uri "/spike/clj") name)
    (let [kn (sec/key-name ["spike" "clj"] (:pub-bytes @test-key))]
      (pkt/build-data
       {:name name
        :meta {:freshness 60000}
        :content "hello from clj-ndn"
        :signer (sec/signer @test-key kn)}))))

(defn- serve-one!
  "Serve exactly one Interest on psock in a future."
  [psock handler]
  (future
    (let [{:keys [payload host port]} (udp/receive! psock)]
      (when-let [data (producer/handle-interest handler payload)]
        (udp/send! psock data host port)))))

(deftest end-to-end-udp
  (let [psock (udp/open 0)
        pport (udp/port psock)
        csock (udp/open 0)
        server (serve-one! psock app-handler)
        interest (pkt/encode-interest {:name (name/from-uri "/spike/clj/v1")
                                       :lifetime 1000})
        verifier (fn [parsed]
                   (sec/ed25519-verify (:pub-bytes @test-key)
                                       (:signed-portion parsed)
                                       (:sig-value parsed)))]
    (try
      (let [{:keys [parsed]} (consumer/fetch! {:socket csock
                                               :interest interest
                                               :host "127.0.0.1"
                                               :port pport
                                               :retx 1
                                               :timeout-ms 500
                                               :verifier verifier})]
        (is (= "/spike/clj/v1" (name/uri (:name parsed))))
        (is (= "hello from clj-ndn" (tlv/utf8-str (:content parsed)))))
      (finally
        (deref server 2000 nil)
        (udp/close! psock)
        (udp/close! csock)))))

(deftest timeout-on-unknown-prefix
  (let [psock (udp/open 0)
        pport (udp/port psock)
        csock (udp/open 0)
        server (serve-one! psock app-handler) ; will return nil -> no reply
        interest (pkt/encode-interest {:name (name/from-uri "/other/x")})]
    (try
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"timed out"
                            (consumer/fetch! {:socket csock
                                              :interest interest
                                              :host "127.0.0.1"
                                              :port pport
                                              :retx 1
                                              :timeout-ms 300})))
      (finally
        (deref server 2000 nil)
        (udp/close! psock)
        (udp/close! csock)))))

(deftest accepts-lp-wrapped-data
  ;; NDNd wraps Data in LpPackets on UDP faces; the consumer must unwrap.
  (let [psock (udp/open 0)
        pport (udp/port psock)
        csock (udp/open 0)
        server (future
                 (let [{:keys [payload host port]} (udp/receive! psock)]
                   (when-let [data (producer/handle-interest app-handler payload)]
                     (udp/send! psock (lp/wrap data) host port))))
        interest (pkt/encode-interest {:name (name/from-uri "/spike/clj/lp")})]
    (try
      (let [{:keys [parsed]} (consumer/fetch! {:socket csock
                                              :interest interest
                                              :host "127.0.0.1"
                                              :port pport
                                              :retx 0
                                              :timeout-ms 500})]
        (is (= "hello from clj-ndn" (tlv/utf8-str (:content parsed)))))
      (finally
        (deref server 2000 nil)
        (udp/close! psock)
        (udp/close! csock)))))

(deftest rejects-tampered-data
  (let [psock (udp/open 0)
        pport (udp/port psock)
        csock (udp/open 0)
        server (serve-one! psock app-handler)
        interest (pkt/encode-interest {:name (name/from-uri "/spike/clj/tamper")})]
    (try
      (let [{:keys [data]} (consumer/fetch! {:socket csock
                                             :interest interest
                                             :host "127.0.0.1"
                                             :port pport
                                             :retx 0
                                             :timeout-ms 500})
            bad (byte-array data)
            needle (.getBytes "hello" "UTF-8")
            idx (loop [i 0]
                  (cond
                    (>= (+ i (alength needle)) (alength bad)) -1
                    (every? #(= (aget needle %) (aget bad (+ i %)))
                            (range (alength needle))) i
                    :else (recur (inc i))))]
        (aset bad idx (unchecked-byte (bit-xor (aget bad idx) 1)))
        (let [parsed (pkt/parse-data bad)]
          (is (not (sec/ed25519-verify (:pub-bytes @test-key)
                                       (:signed-portion parsed)
                                       (:sig-value parsed))))))
      (finally
        (deref server 2000 nil)
        (udp/close! psock)
        (udp/close! csock)))))
