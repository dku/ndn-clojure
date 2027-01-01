(ns check
  "Fetch through the real forwarder: consumer -> NDNd (127.0.0.1:16363) ->
  /spike/ring route -> ndn-ring demo (udp4://127.0.0.1:17374)."
  (:require [icn-clj.face.udp :as udp]
            [icn-clj.consumer :as consumer]
            [icn-clj.packet :as pkt]
            [icn-clj.name :as name]
            [icn-clj.tlv :as tlv]))

(defn -main [& _]
  (let [sock (udp/open 0)
        fw {:socket sock :host "127.0.0.1" :port 16363 :retx 1 :timeout-ms 1000}
        fetch (fn [interest label]
                (let [{:keys [parsed]} (consumer/fetch! (assoc fw :interest interest))]
                  (println (str label " -> " (tlv/utf8-str (:content parsed))))))]
    (fetch (pkt/encode-interest {:name (name/from-uri "/spike/ring/api/notes")})
           "GET  /spike/ring/api/notes")
    (fetch (pkt/encode-interest {:name (name/from-uri "/spike/ring/api/notes/p1")
                                 :params (tlv/utf8 "hello through NDNd")})
           "POST /spike/ring/api/notes/p1 (unique name)")
    ;; The POST answer may be served from the CS under the same name; the
    ;; mutation itself is confirmed by reading the created note.
    (fetch (pkt/encode-interest {:name (name/from-uri "/spike/ring/api/notes/3")
                                 :must-be-fresh? true})
           "GET  /spike/ring/api/notes/3 (fresh)")
    (fetch (pkt/encode-interest {:name (name/from-uri "/spike/ring/api/notes/1")})
           "GET  /spike/ring/api/notes/1")
    (udp/close! sock)))
