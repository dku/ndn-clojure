(ns segmented-producer
  "Example segmented producer for /spike/seg: a 720-byte object split into
  12 segments of 60 bytes, version named by startup time, FinalBlockId in
  MetaInfo. Serves discovery Interests (/spike/seg[/<version>]) with
  segment 0 and segment Interests by exact name."
  (:require [clj-ndn.face.udp :as udp]
            [clj-ndn.producer :as producer]
            [clj-ndn.packet :as pkt]
            [clj-ndn.name :as name]
            [clj-ndn.security :as sec]
            [clj-ndn.tlv :as tlv]))

(def seg-prefix ["spike" "seg"])
(def seg-size 60)
(def object-size 720)

(defn -main [& args]
  (let [port (if-let [p (first args)] (Integer/parseInt p) 17376)
        key-state (sec/load-key "seg-key.edn")
        kn (sec/key-name seg-prefix (:pub-bytes key-state))
        signer (sec/signer key-state kn)
        version (str "v" (System/currentTimeMillis))
        content (byte-array (map unchecked-byte (range object-size)))
        segs (mapv #(byte-array %) (partition-all seg-size (vec content)))
        final (dec (count segs))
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
                        seg-index
                        (pkt/build-data {:name (name/append seg-prefix version (str seg-index))
                                         :meta {:final-block-id final :freshness 60000}
                                         :content (segs seg-index)
                                         :signer signer})
                        :else nil))))
        socket (udp/open port)]
    (println (str "Segmented producer on udp4://127.0.0.1:" port))
    (println (str "Object /spike/seg/" version ": " object-size " bytes in "
                  (count segs) " segments of " seg-size))
    (println (str "KeyName " (name/uri kn)))
    (println (str "PublicKey " (tlv/bytes->hex (:pub-bytes key-state))))
    (flush)
    (producer/serve! socket handler)))
