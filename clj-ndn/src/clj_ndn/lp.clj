(ns clj-ndn.lp
  "NDNLPv2: LpPacket (type 100) with a Fragment (type 80) carrying the L3
  packet. NDNd's UDP faces deliver Interests wrapped in LpPackets (often with
  a PitToken); replies may be bare L3 packets."
  (:require [clj-ndn.tlv :as tlv]))

(def LP-PACKET 100)
(def FRAGMENT 80)
(def PIT-TOKEN 0x62)

(defn unwrap
  "Return the L3 packet bytes: if the packet is an LpPacket, the Fragment
  payload; otherwise the packet itself."
  ^bytes [^bytes packet]
  (let [{:keys [type value]} (tlv/read-tlv packet 0)]
    (if (= type LP-PACKET)
      (some (fn [{:keys [type value]}] (when (= type FRAGMENT) value))
            (tlv/walk value))
      packet)))

(defn wrap
  "Wrap an L3 packet in an LpPacket with a single Fragment and an optional
  6-byte PitToken."
  ^bytes ([fragment] (wrap fragment nil))
  ([fragment pit-token]
   (tlv/tlv LP-PACKET
            (tlv/cat-bytes
             (when pit-token (tlv/tlv PIT-TOKEN pit-token))
             (tlv/tlv FRAGMENT fragment)))))
