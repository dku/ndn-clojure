(ns clj-ndn.producer
  "Producers: turn incoming Interests into Data packets.
  handle-interest is the pure core; run! is the serving loop."
  (:require [clj-ndn.lp :as lp]
            [clj-ndn.packet :as pkt]
            [clj-ndn.face.udp :as udp]))

(defn handle-interest
  "Parse (and LP-unwrap) a wire packet. When it is an Interest, call
  (handler interest-map); the handler returns encoded Data bytes or nil.
  Returns the handler's result."
  [handler ^bytes payload]
  (when-let [interest (pkt/parse-interest (lp/unwrap payload))]
    (handler interest)))

(defn serve!
  "Serve forever on a UDP socket. For each incoming datagram, calls
  (handler interest-map); a non-nil result (encoded Data bytes) is sent back
  to the source address. Never returns."
  [^java.net.DatagramSocket socket handler]
  (loop []
    (let [{:keys [payload host port]} (udp/receive! socket)]
      (try
        (when-let [data (handle-interest handler payload)]
          (udp/send! socket data host port))
        (catch Exception e
          (binding [*out* *err*]
            (println (str "clj-ndn.producer: " (.getMessage e))))))
      (recur))))
