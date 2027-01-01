(ns clj-ndn.segmented-test
  (:require [clojure.test :refer [deftest is testing]]
            [clj-ndn.face.udp :as udp]
            [clj-ndn.producer :as producer]
            [clj-ndn.consumer :as consumer]
            [clj-ndn.segmented :as seg]
            [clj-ndn.packet :as pkt]
            [clj-ndn.name :as name]
            [clj-ndn.security :as sec]
            [clj-ndn.tlv :as tlv]))

(def seg-prefix ["spike" "seg"])
(def version "v42")
(def seg-size 40)

(defn- signed-chunks [content key-state]
  (let [signer (sec/signer key-state
                           (sec/key-name seg-prefix (:pub-bytes key-state)))
        segs (mapv #(byte-array %) (partition-all seg-size (vec content)))
        final (dec (count segs))]
    {:segs segs :final final :signer signer}))

(defn- segment-handler [content key-state]
  (let [{:keys [segs final signer]} (signed-chunks content key-state)]
    (fn [{:keys [name]}]
      (when (name/prefix-of? seg-prefix name)
        (let [path (vec (drop (count seg-prefix) name))
              n (count path)
              seg-index (when (and (= n 2)
                                   (re-matches #"[0-9]+" (name/component-at path 1)))
                          (Long/parseLong (name/component-at path 1)))]
          (cond
            ;; discovery Interest: /spike/seg or /spike/seg/<version>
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

(defn- serve! [psock handler n]
  (future
    (dotimes [_ n]
      (let [{:keys [payload host port]} (udp/receive! psock)]
        (when-let [data (producer/handle-interest handler payload)]
          (udp/send! psock data host port))))))

(defn- verifier [key-state]
  (fn [parsed]
    (sec/ed25519-verify (:pub-bytes key-state)
                        (:signed-portion parsed)
                        (:sig-value parsed))))

(deftest final-block-id-roundtrip
  (let [key (sec/generate-key)
        signer (sec/signer key (sec/key-name ["a"] (:pub-bytes key)))
        data (pkt/build-data {:name (name/from-uri "/a/b")
                              :meta {:final-block-id 6 :freshness 1000}
                              :content "x"
                              :signer signer})
        parsed (pkt/parse-data data)]
    (is (= 6 (:final-block-id (:meta parsed))))
    (is (= 1000 (:freshness (:meta parsed))))))

(deftest fetch-and-reassemble
  (let [content (byte-array (map unchecked-byte (range 250)))  ; 7 segments of 40
        key-state (sec/generate-key)
        handler (segment-handler content key-state)
        psock (udp/open 0)
        pport (udp/port psock)
        server (serve! psock handler 7)   ; 1 discovery + 6 segments
        csock (udp/open 0)]
    (try
      (let [result (seg/segmented-fetch! {:socket csock
                                          :host "127.0.0.1"
                                          :port pport
                                          :name (name/from-uri "/spike/seg")
                                          :verifier (verifier key-state)
                                          :retx 1
                                          :timeout-ms 500
                                          :parallel 2})]
        (is (java.util.Arrays/equals content (:content result)))
        (is (= 6 (:final-block-id result)))
        (is (= 7 (:segments result)))
        (is (= "v42" (:version result)))
        (is (:verified result))
        (is (= "/spike/seg/v42" (name/uri (:prefix result)))))
      (finally
        (deref server 5000 nil)
        (udp/close! psock)
        (udp/close! csock)))))

(deftest single-segment-object
  (let [content (byte-array (map unchecked-byte (range 20)))
        key-state (sec/generate-key)
        handler (segment-handler content key-state)
        psock (udp/open 0)
        pport (udp/port psock)
        server (serve! psock handler 1)   ; discovery only, segment 0
        csock (udp/open 0)]
    (try
      (let [result (seg/segmented-fetch! {:socket csock
                                          :host "127.0.0.1"
                                          :port pport
                                          :name (name/from-uri "/spike/seg")
                                          :verifier (verifier key-state)
                                          :retx 1
                                          :timeout-ms 500})]
        (is (java.util.Arrays/equals content (:content result)))
        (is (= 0 (:final-block-id result)))
        (is (= 1 (:segments result))))
      (finally
        (deref server 5000 nil)
        (udp/close! psock)
        (udp/close! csock)))))

(deftest rejects-tampered-segment
  (let [content (byte-array (map unchecked-byte (range 100)))  ; 3 segments
        key-state (sec/generate-key)
        wrong-key (sec/generate-key)
        {:keys [segs final signer]} (signed-chunks content key-state)
        ;; segment 2 signed by a DIFFERENT key: structurally valid, but the
        ;; verifier (pinned to key-state) must reject it.
        wrong-signer (sec/signer wrong-key (sec/key-name seg-prefix (:pub-bytes wrong-key)))
        tampered (pkt/build-data {:name (name/append seg-prefix version "2")
                                  :meta {:final-block-id final :freshness 60000}
                                  :content (segs 2)
                                  :signer wrong-signer})
        handler (fn [{:keys [name]}]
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
                        (= seg-index 2) tampered
                        seg-index
                        (pkt/build-data {:name (name/append seg-prefix version (str seg-index))
                                         :meta {:final-block-id final :freshness 60000}
                                         :content (segs seg-index)
                                         :signer signer})
                        :else nil))))
        psock (udp/open 0)
        pport (udp/port psock)
        server (serve! psock handler 3)   ; discovery + seg1 + seg2 (retx 0)
        csock (udp/open 0)]
    (try
      (is (thrown-with-msg? Exception #"timed out"
                            (seg/segmented-fetch! {:socket csock
                                                   :host "127.0.0.1"
                                                   :port pport
                                                   :name (name/from-uri "/spike/seg")
                                                   :verifier (verifier key-state)
                                                   :retx 0
                                                   :timeout-ms 500})))
      (finally
        (deref server 5000 nil)
        (udp/close! psock)
        (udp/close! csock)))))
