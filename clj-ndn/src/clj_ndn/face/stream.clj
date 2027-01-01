(ns clj-ndn.face.stream
  "Unix and TCP stream faces, NDNd-compatible.

  NDNd's stream listeners (unix, tcp) run the NDNLP link service with
  fragmentation disabled: each packet is one LpPacket encoded as a TLV block
  on the stream. There is no extra length framing: the receiver parses one
  top-level TLV (VarNumber type + VarNumber length + value) per packet. The
  same lp/wrap + lp/unwrap logic as the UDP face applies.

  TCP faces use blocking Socket IO with SoTimeout. Unix faces are
  channel-based (macOS SocketChannel.socket() is unsupported for AF_UNIX) and
  use a Selector for read timeouts."
  (:require [clj-ndn.tlv :as tlv]
            [clj-ndn.producer :as producer])
  (:import [java.io BufferedInputStream BufferedOutputStream DataInputStream
            DataOutputStream EOFException IOException]
           [java.net InetSocketAddress Socket SocketTimeoutException
            StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio ByteBuffer]
           [java.nio.channels Channels Selector SelectionKey SocketChannel]))

;; ---------------------------------------------------------------------------
;; TLV readers (blocking stream and non-blocking channel variants)
;; ---------------------------------------------------------------------------

(defn- read-u8!
  ^long [^DataInputStream in]
  (let [b (.read in)]
    (when (neg? b)
      (throw (EOFException. "stream closed")))
    b))

(defn- read-varint-stream!
  ^long [^DataInputStream in]
  (let [first (read-u8! in)]
    (if (< first 0xFD)
      first
      (let [n (case first 0xFD 2, 0xFE 4, 0xFF 8)
            buf (byte-array n)]
        (.readFully in buf)
        (reduce (fn [acc b] (+ (bit-shift-left acc 8) (bit-and b 0xff)))
                0 buf)))))

(defn- read-tlv-stream!
  "Read one complete TLV block from the stream face; nil on EOF."
  ^bytes [{:keys [^DataInputStream in]}]
  (try
    (let [type (read-varint-stream! in)
          len (read-varint-stream! in)
          value (byte-array len)]
      (.readFully in value)
      (tlv/cat-bytes (tlv/encode-varint type) (tlv/encode-varint len) value))
    (catch EOFException _ nil)))

(defn- read-u8-ch!
  ^long [^SocketChannel ch]
  (let [buf (ByteBuffer/allocate 1)]
    (loop []
      (let [n (.read ch buf)]
        (cond
          (= n -1) (throw (EOFException. "stream closed"))
          (= n 0) (recur)
          :else (let [b (aget (.array buf) 0)]
                  (.clear buf)
                  (bit-and b 0xff)))))))

(defn- read-varint-ch!
  ^long [^SocketChannel ch]
  (let [first (read-u8-ch! ch)]
    (if (< first 0xFD)
      first
      (let [n (case first 0xFD 2, 0xFE 4, 0xFF 8)
            buf (ByteBuffer/allocate n)]
        (loop [got 0]
          (let [r (.read ch buf)]
            (cond
              (= r -1) (throw (EOFException. "stream closed"))
              (zero? r) (recur got)
              :else (let [got (+ got r)]
                      (if (< got n) (recur got) got)))))
        (.flip buf)
        (reduce (fn [acc _] (+ (bit-shift-left acc 8) (.get buf)))
                0 (range n))))))

(defn- read-tlv-ch!
  "Read one complete TLV block from a channel; nil on EOF."
  ^bytes [^SocketChannel ch]
  (try
    (let [type (read-varint-ch! ch)
          len (read-varint-ch! ch)
          buf (ByteBuffer/allocate len)]
      (loop [got 0]
        (let [r (.read ch buf)]
          (cond
            (= r -1) (throw (EOFException. "stream closed"))
            (zero? r) (recur got)
            :else (let [got (+ got r)]
                    (if (< got len) (recur got) got)))))
      (tlv/cat-bytes (tlv/encode-varint type)
                     (tlv/encode-varint len)
                     (.array buf)))
    (catch EOFException _ nil)))

(defn- await-readable!
  "Wait up to timeout-ms for the channel to become readable; throw
  SocketTimeoutException on expiry (nil timeout = wait forever)."
  [^SocketChannel ch timeout-ms]
  (when timeout-ms
    (with-open [sel (Selector/open)]
      (.register ch sel SelectionKey/OP_READ)
      (when (zero? (.select sel (long timeout-ms)))
        (throw (SocketTimeoutException. "stream read timeout"))))))

;; ---------------------------------------------------------------------------
;; faces
;; ---------------------------------------------------------------------------

(defn- face-from-socket
  "Build a face around an already-connected Socket (TCP client or server)."
  [^Socket socket uri]
  {:type :tcp
   :uri uri
   :socket socket
   :channel nil
   :in (DataInputStream. (BufferedInputStream. (.getInputStream socket)))
   :out (DataOutputStream. (BufferedOutputStream. (.getOutputStream socket)))})

(defn- face-from-channel
  "Build a face around an already-connected Unix SocketChannel. The channel
  stays NON-blocking: read timeouts use a Selector, and the channel readers
  loop on zero-length reads."
  [^SocketChannel ch uri]
  (.configureBlocking ch false)
  {:type :unix
   :uri uri
   :socket nil
   :channel ch
   :in nil
   :out nil})

(defn open-unix
  "Connect to a Unix-domain stream listener (e.g. NDNd's unix://<path>)."
  [path]
  (let [ch (SocketChannel/open StandardProtocolFamily/UNIX)]
    (.connect ch (UnixDomainSocketAddress/of (str path)))
    (face-from-channel ch (str "unix://" path))))

(defn open-tcp
  "Connect to a TCP stream listener (e.g. NDNd's tcp listener)."
  ([host port] (open-tcp host port {}))
  ([host port {:keys [connect-timeout-ms]}]
   (let [sock (Socket.)]
     (.setTcpNoDelay sock true)
     (.connect sock (InetSocketAddress. (str host) (int port))
               (int (or connect-timeout-ms 2000)))
     (face-from-socket sock (str "tcp://" host ":" port)))))

(defn wrap-socket
  "Server side (TCP): build a face around an accepted Socket."
  [^Socket socket uri]
  (face-from-socket socket uri))

(defn wrap-channel
  "Server side (Unix): build a face around an accepted SocketChannel."
  [^SocketChannel ch uri]
  (face-from-channel ch uri))

;; ---------------------------------------------------------------------------
;; IO
;; ---------------------------------------------------------------------------

(defn- send-bytes-ch!
  "Write all bytes to a non-blocking channel, looping on zero-length writes."
  [^SocketChannel ch ^bytes data]
  (let [buf (ByteBuffer/wrap data)]
    (loop []
      (when (.hasRemaining buf)
        (let [n (.write ch buf)]
          (when-not (= n -1)
            (recur)))))))

(defn send!
  "Write one packet (an LpPacket TLV, as produced by lp/wrap) to the stream."
  [{:keys [^DataOutputStream out ^SocketChannel channel]} ^bytes data]
  (if channel
    (send-bytes-ch! channel data)
    (do
      (.write out data)
      (.flush out))))

(defn receive!
  "Read one TLV packet from the stream; nil on EOF. Honors the per-read
  timeout set with set-timeout! (SocketTimeoutException on expiry)."
  [face]
  (if-let [ch (:channel face)]
    (do
      (await-readable! ch (:timeout-ms face))
      (read-tlv-ch! ch))
    (read-tlv-stream! face)))

(defn set-timeout!
  "Per-read timeout in ms (SocketTimeoutException from receive! when it
  expires). Applies to the next receive! on this face."
  [face ms]
  (if-let [^Socket socket (:socket face)]
    (do (.setSoTimeout socket (int ms)) face)
    (assoc face :timeout-ms ms)))

(defn close!
  [{:keys [^Socket socket ^SocketChannel channel]}]
  (try
    (cond
      socket (.close socket)
      channel (.close channel))
    (catch IOException _ nil)))

(defn serve-connection!
  "Serve one connection until EOF: read TLV packets, run the producer
  handler on each, write the returned Data bytes back. handler is a
  clj-ndn.producer handler (Interest map -> Data bytes or nil)."
  [face handler]
  (try
    (loop []
      (when-let [payload (receive! face)]
        (try
          (when-let [data (producer/handle-interest handler payload)]
            (send! face data))
          (catch Exception e
            (binding [*out* *err*]
              (println (str "clj-ndn.face.stream: " (.getMessage e))))))
        (recur)))
    (finally (close! face))))

(defn serve-socket!
  "Server side (TCP): serve an accepted Socket until EOF."
  [^Socket socket uri handler]
  (serve-connection! (face-from-socket socket uri) handler))

(defn serve-channel!
  "Server side (Unix): serve an accepted SocketChannel until EOF."
  [^SocketChannel ch uri handler]
  (serve-connection! (face-from-channel ch uri) handler))
