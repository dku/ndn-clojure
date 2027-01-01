(ns clj-ndn.tlv-test
  (:require [clojure.test :refer [deftest is testing]]
            [clj-ndn.tlv :as tlv]))

(defn ubytes
  "Unsigned octet values of a byte array (Clojure seqs give signed bytes)."
  [^bytes b]
  (mapv #(bit-and % 0xff) b))

(deftest varint-round-trip
  (doseq [n [0 1 127 128 252 253 254 255 256 65535 65536 4294967295 4294967296
             1099511627776]]
    (let [enc (tlv/encode-varint n)
          [v next] (tlv/read-varint enc 0)]
      (is (= n v) (str "value " n))
      (is (= (alength enc) next) (str "consumed " n)))))

(deftest varint-encodings
  (is (= [0x94] (ubytes (tlv/encode-varint 148))))
  (is (= [0xFD 0x01 0x00] (ubytes (tlv/encode-varint 256))))
  (is (= [0xFE 0x00 0x01 0x00 0x00] (ubytes (tlv/encode-varint 65536))))
  (is (= [0xFF 0x00 0x00 0x00 0x01 0x00 0x00 0x00 0x00]
         (ubytes (tlv/encode-varint 4294967296)))))

(deftest nni-lengths
  (is (= 1 (alength (tlv/nni 0))))
  (is (= 1 (alength (tlv/nni 255))))
  (is (= 2 (alength (tlv/nni 256))))
  (is (= 2 (alength (tlv/nni 60000))))
  (is (= 4 (alength (tlv/nni 3600000))))
  (is (= [0x00 0x36 0xEE 0x80] (ubytes (tlv/nni 3600000))))
  (is (= 3600000 (tlv/nni->long (tlv/nni 3600000))))
  (is (= 60000 (tlv/nni->long (tlv/nni 60000))))
  (is (thrown? IllegalArgumentException (tlv/nni->long (byte-array [1 2 3])))))

(deftest tlv-round-trip
  (let [block (tlv/tlv 7 (tlv/utf8 "hello"))
        {:keys [type value next]} (tlv/read-tlv block 0)]
    (is (= 7 type))
    (is (= "hello" (tlv/utf8-str value)))
    (is (= (alength block) next))))

(deftest tlv-walk
  (let [block (tlv/cat-bytes (tlv/tlv 1 (byte-array 1))
                             (tlv/tlv 2 (byte-array 2))
                             (tlv/tlv 3 (byte-array 3)))]
    (is (= [1 2 3] (mapv :type (tlv/walk block))))))

(deftest hex-round-trip
  (let [b (byte-array (map unchecked-byte [0x00 0x7f 0x80 0xea 0xff]))]
    (is (= (ubytes b) (ubytes (tlv/hex->bytes (tlv/bytes->hex b)))))))
