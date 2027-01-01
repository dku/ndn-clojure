(ns segmented-check
  "Fetch the segmented object /spike/seg through the real forwarder
  (127.0.0.1:16363) with the segmented consumer and print the result."
  (:require [clj-ndn.face.udp :as udp]
            [clj-ndn.segmented :as seg]
            [clj-ndn.name :as name]
            [clj-ndn.tlv :as tlv]))

(defn -main [& _]
  (let [socket (udp/open 0)
        t0 (System/nanoTime)
        result (seg/segmented-fetch! {:socket socket
                                      :host "127.0.0.1"
                                      :port 16363
                                      :name (name/from-uri "/spike/seg")
                                      :retx 1
                                      :timeout-ms 1000
                                      :parallel 4})
        ms (/ (- (System/nanoTime) t0) 1e6)]
    (println (str "prefix     " (name/uri (:prefix result))))
    (println (str "version    " (:version result)))
    (println (str "segments   " (:segments result)
                  "  final-block-id " (:final-block-id result)))
    (println (str "content    " (alength (:content result)) " bytes"))
    (println (str "first/last " (aget ^bytes (:content result) 0) " "
                  (aget ^bytes (:content result) (dec (alength (:content result))))))
    (println (format "fetched in %.1f ms" ms))
    (udp/close! socket)))
