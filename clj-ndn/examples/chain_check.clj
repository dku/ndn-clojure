(ns chain-check
  "Fetch /site/app/data/1 and validate the certificate chain up to the pinned
  root key name (argv 1). argv 2 = app-data port (default 16363, the
  forwarder); argv 3 = certificate-fetch port (default = app port). NDNd
  v1.5.3 drops Data containing MetaInfo ValidityPeriod (unrecognized critical
  TLV 253), so certificates can be fetched directly from the producer while
  the app Data still goes through the forwarder."
  (:require [clj-ndn.face.udp :as udp]
            [clj-ndn.consumer :as consumer]
            [clj-ndn.trust :as trust]
            [clj-ndn.packet :as pkt]
            [clj-ndn.name :as name]
            [clj-ndn.tlv :as tlv]))

(defn -main [& args]
  (let [anchor (first args)
        _ (when-not anchor
            (println "usage: chain-check <root-key-name-uri> [app-port] [cert-port]")
            (System/exit 1))
        app-port (if-let [p (second args)] (Integer/parseInt p) 16363)
        cert-port (if-let [p (nth args 2 nil)] (Integer/parseInt p) app-port)
        socket (udp/open 0)
        last-error (atom nil)
        verifier (trust/chain-verifier
                  {:anchors #{anchor}
                   :fetch {:socket socket :host "127.0.0.1" :port cert-port
                           :retx 1 :timeout-ms 500}
                   :last-error last-error})
        interest (pkt/encode-interest {:name (name/from-uri "/site/app/data/1")})]
    (try
      (let [t0 (System/nanoTime)
            {:keys [parsed]} (consumer/fetch! {:socket socket
                                               :host "127.0.0.1"
                                               :port app-port
                                               :interest interest
                                               :retx 1
                                               :timeout-ms 800
                                               :verifier verifier})
            ms (/ (- (System/nanoTime) t0) 1e6)]
        (println (str "content: " (tlv/utf8-str (:content parsed))))
        (println (format "chain verified in %.1f ms (app Data via port %d, 3 certs via port %d)"
                         ms app-port cert-port)))
      (catch Exception e
        (println (str "FAILED: " (ex-message e)
                      (when @last-error
                        (str " [" (ex-message @last-error) "]"))))
        (System/exit 1))
      (finally (udp/close! socket)))))
