(ns stream-check
  "Fetch /spike/clj through the real NDNd forwarder over BOTH new
  transports: the Unix stream socket and the TCP listener (127.0.0.1:16363).
  The spike producer answers on its UDP face behind the forwarder."
  (:require [clj-ndn.face.stream :as stream]
            [clj-ndn.consumer :as consumer]
            [clj-ndn.packet :as pkt]
            [clj-ndn.name :as name]
            [clj-ndn.tlv :as tlv]))

(defn- fetch-via [label face]
  (let [interest (pkt/encode-interest {:name (name/from-uri "/spike/clj/v1")})
        t0 (System/nanoTime)
        {:keys [parsed]} (consumer/fetch! {:face face
                                           :interest interest
                                           :retx 1
                                           :timeout-ms 1000})
        ms (/ (- (System/nanoTime) t0) 1e6)]
    (println (format "%-10s %s -> %s (%.1f ms)"
                     label (:uri face)
                     (tlv/utf8-str (:content parsed)) ms))))

(defn -main [& args]
  (let [unix-path (or (first args)
                      (str (System/getProperty "user.home")
                           "/Documents/ndn-clojure/spike/ndnd.sock"))]
    ;; Unix stream face
    (let [face (stream/open-unix unix-path)]
      (fetch-via "unix" face)
      (stream/close! face))
    ;; TCP face
    (let [face (stream/open-tcp "127.0.0.1" 16363)]
      (fetch-via "tcp" face)
      (stream/close! face))))
