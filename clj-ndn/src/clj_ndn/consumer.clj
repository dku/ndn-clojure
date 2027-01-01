(ns clj-ndn.consumer
  "Consumers: express Interests and wait for Data with retransmission.

  Works over either transport:
    :socket :host :port  a UDP socket and destination (forwarder or producer)
    :face                a stream face from clj-ndn.face.stream"
  (:require [clj-ndn.face.udp :as udp]
            [clj-ndn.face.stream :as stream]
            [clj-ndn.lp :as lp]
            [clj-ndn.packet :as pkt])
  (:import [java.net DatagramSocket SocketTimeoutException]
           [java.io EOFException]))

(defn await-udp!
  "Receive one datagram, or nil after timeout-ms (the socket's SO timeout is
  set and left in place)."
  [^DatagramSocket socket timeout-ms]
  (.setSoTimeout socket (int timeout-ms))
  (try
    (udp/receive! socket)
    (catch SocketTimeoutException _
      nil)))

(defn- await-stream!
  "Read one TLV packet from the stream, or nil on timeout/EOF."
  [face timeout-ms]
  (let [face (stream/set-timeout! face timeout-ms)]
    (try
      (stream/receive! face)
      (catch SocketTimeoutException _
        nil)
      (catch EOFException _
        nil))))

(defn- send-interest! [opts ^bytes interest]
  (if-let [face (:face opts)]
    (stream/send! face interest)
    (udp/send! ^DatagramSocket (:socket opts) interest
               (str (:host opts)) (int (:port opts)))))

(defn- await-packet! [opts timeout-ms]
  (if-let [face (:face opts)]
    (when-let [payload (await-stream! face timeout-ms)]
      {:payload payload})
    (await-udp! (:socket opts) timeout-ms)))

(defn fetch!
  "Send an Interest and wait for matching Data.
    :interest     encoded Interest bytes
    :face         stream face (clj-ndn.face.stream), OR
    :socket       UDP socket with
    :host :port   destination (a forwarder or a direct producer)
    :retx         retransmissions after a timeout (default 2)
    :timeout-ms   per-attempt timeout (default 4000)
    :verifier     optional (fn [parsed-data] bool) to reject bad Data
  Returns {:data bytes, :parsed map, :attempts n} or throws
  (ex-info \"timeout\" ...) when the deadline passes."
  [{:keys [interest retx timeout-ms verifier]
    :or {retx 2 timeout-ms 4000}
    :as opts}]
  (let [deadline (fn [] (throw (ex-info "Interest timed out" {})))]
    (loop [attempt 0]
      (send-interest! opts ^bytes interest)
      (if-let [recv (await-packet! opts timeout-ms)]
        (if-let [parsed (pkt/parse-data (lp/unwrap (:payload recv)))]
          (if (or (nil? verifier) (verifier parsed))
            {:data (:payload recv) :parsed parsed :attempts (inc attempt)}
            (if (< attempt retx)
              (recur (inc attempt))
              (deadline)))
          (if (< attempt retx)
            (recur (inc attempt))
            (deadline)))
        (if (< attempt retx)
          (recur (inc attempt))
          (deadline))))))
