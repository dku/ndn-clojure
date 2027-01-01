(ns clj-ndn.face.udp
  "UDP face: one NDN packet per datagram. Bind to IPv4 explicitly; on macOS
  the JVM otherwise lands on an IPv6 socket that misses IPv4 datagrams, so
  run with -J-Djava.net.preferIPv4Stack=true."
  (:import [java.net DatagramPacket DatagramSocket InetAddress]))

(defn open
  "Open a UDP socket on 127.0.0.1:port. port 0 picks an ephemeral port."
  [port]
  (DatagramSocket. (int port) (InetAddress/getByName "127.0.0.1")))

(defn port
  "The bound local port."
  [^DatagramSocket socket]
  (.getLocalPort socket))

(defn receive!
  "Block until a datagram arrives. Returns {:payload bytes, :host string,
  :port int}."
  [^DatagramSocket socket]
  (let [buf (byte-array 8800)
        pkt (DatagramPacket. buf (alength buf))]
    (.receive socket pkt)
    {:payload (java.util.Arrays/copyOfRange buf 0 (.getLength pkt))
     :host (.getHostAddress (.getAddress pkt))
     :port (.getPort pkt)}))

(defn send!
  "Send a datagram."
  [^DatagramSocket socket ^bytes data host port]
  (.send socket (DatagramPacket. data (alength data)
                                 (InetAddress/getByName host) (int port))))

(defn close!
  [^DatagramSocket socket]
  (.close socket))
