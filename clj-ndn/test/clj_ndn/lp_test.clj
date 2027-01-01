(ns clj-ndn.lp-test
  (:require [clojure.test :refer [deftest is]]
            [clj-ndn.lp :as lp]
            [clj-ndn.packet :as pkt]
            [clj-ndn.name :as name]
            [clj-ndn.tlv :as tlv]))

(deftest wrap-unwrap
  (let [inner (pkt/encode-interest {:name (name/from-uri "/a/b")})
        wrapped (lp/wrap inner (tlv/hex->bytes "010203040506"))]
    (is (= [100] (seq (map :type (tlv/walk wrapped)))))
    (is (= (seq inner) (seq (lp/unwrap wrapped))))))

(deftest bare-passthrough
  (let [inner (pkt/encode-interest {:name (name/from-uri "/a/b")})]
    (is (= (seq inner) (seq (lp/unwrap inner))))))

(deftest unwrap-ndnd-frame
  ;; The exact LpPacket shape NDNd's UDP face delivers: PitToken + Fragment.
  (let [fragment (tlv/tlv 5 (tlv/utf8 "x"))
        frame (tlv/cat-bytes
               (tlv/tlv 100 (tlv/cat-bytes
                             (tlv/tlv 0x62 (tlv/hex->bytes "000000000001"))
                             (tlv/tlv 80 fragment))))]
    (is (= (seq fragment) (seq (lp/unwrap frame))))))
