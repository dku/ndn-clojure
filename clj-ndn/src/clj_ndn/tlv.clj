(ns clj-ndn.tlv
  "NDN TLV wire format: VarNumber (253-style), TLV blocks, and
  NonNegativeInteger values. NDN Packet Format Specification v0.3."
  (:import [java.io ByteArrayOutputStream]
           [java.nio.charset StandardCharsets]))

;; ---------------------------------------------------------------------------
;; VarNumber (NDN 253-style, NOT the 7-bit varint)
;; ---------------------------------------------------------------------------

(defn write-varint!
  "Write n as a VarNumber into the ByteArrayOutputStream."
  [^ByteArrayOutputStream out n]
  (let [n (long n)]
    (cond
      (neg? n) (throw (IllegalArgumentException. "negative varint"))
      (< n 253) (.write out (int n))
      (< n 65536) (do (.write out (int 0xFD))
                      (.write out (int (bit-shift-right n 8)))
                      (.write out (int (bit-and n 0xff))))
      (< n 4294967296) (do (.write out (int 0xFE))
                           (dotimes [i 4]
                             (.write out (int (bit-and
                                                (bit-shift-right n (* 8 (- 3 i)))
                                                0xff)))))
      :else (do (.write out (int 0xFF))
                (dotimes [i 8]
                  (.write out (int (bit-and
                                     (bit-shift-right n (* 8 (- 7 i)))
                                     0xff))))))))

(defn encode-varint
  "Encode n as a standalone VarNumber byte array."
  ^bytes [n]
  (let [out (ByteArrayOutputStream.)]
    (write-varint! out n)
    (.toByteArray out)))

(defn read-varint
  "Decode a VarNumber starting at offset. Returns [value next-offset]."
  [^bytes b offset]
  (let [need (fn [n]
               (when (> (+ offset 1 n) (alength b))
                 (throw (IllegalArgumentException. "truncated varint"))))
        first-byte (bit-and (aget b offset) 0xff)]
    (case first-byte
      0xFD (do (need 2)
               [(bit-or (bit-shift-left (bit-and (aget b (inc offset)) 0xff) 8)
                        (bit-and (aget b (+ offset 2)) 0xff))
                (+ offset 3)])
      0xFE (do (need 4)
               [(reduce (fn [acc i]
                          (bit-or (bit-shift-left acc 8)
                                  (bit-and (aget b (+ offset 1 i)) 0xff)))
                        0 (range 4))
                (+ offset 5)])
      0xFF (do (need 8)
               [(reduce (fn [acc i]
                          (bit-or (bit-shift-left acc 8)
                                  (bit-and (aget b (+ offset 1 i)) 0xff)))
                        0 (range 8))
                (+ offset 9)])
      [first-byte (inc offset)])))

;; ---------------------------------------------------------------------------
;; Byte helpers
;; ---------------------------------------------------------------------------

(defn cat-bytes
  "Concatenate byte arrays (nil elements are skipped)."
  ^bytes [& arrays]
  (let [out (ByteArrayOutputStream.)]
    (doseq [^bytes a (remove nil? arrays)]
      (.write out a))
    (.toByteArray out)))

(defn bytes->hex
  "Lowercase hex string of a byte array."
  [^bytes b]
  (apply str (map #(format "%02x" (bit-and % 0xff)) b)))

(defn hex->bytes
  "Byte array from a hex string."
  ^bytes [s]
  (byte-array (map #(unchecked-byte (Integer/parseInt (apply str %) 16))
                   (partition 2 s))))

(defn utf8 ^bytes [s] (.getBytes (str s) StandardCharsets/UTF_8))
(defn utf8-str [^bytes b] (String. b StandardCharsets/UTF_8))

;; ---------------------------------------------------------------------------
;; TLV blocks
;; ---------------------------------------------------------------------------

(defn tlv
  "Encode a TLV block. value is a byte array, or anything else is stringified
  as UTF-8."
  ^bytes [type value]
  (let [^bytes v (if (bytes? value)
                   value
                   (utf8 value))
        out (ByteArrayOutputStream.)]
    (write-varint! out type)
    (write-varint! out (alength v))
    (.write out v)
    (.toByteArray out)))

(defn read-tlv
  "Decode one TLV block at offset. Returns {:type :value :next}, where value
  is a byte array and next is the offset after the block."
  [^bytes b offset]
  (let [[type o1] (read-varint b offset)
        [len o2] (read-varint b o1)
        end (+ o2 len)]
    (when (> end (alength b))
      (throw (IllegalArgumentException. "truncated TLV")))
    {:type type
     :value (java.util.Arrays/copyOfRange b o2 end)
     :next end}))

(defn walk
  "Lazily decode all TLV blocks from offset to the end of b."
  ([^bytes b] (walk b 0))
  ([^bytes b offset]
   (letfn [(step [off]
             (lazy-seq
              (when (< off (alength b))
                (let [{:keys [type value next]} (read-tlv b off)]
                  (cons {:type type :value value}
                        (step next))))))]
     (step offset))))

;; ---------------------------------------------------------------------------
;; NonNegativeInteger (1, 2, 4, or 8 octets, big-endian, minimal)
;; ---------------------------------------------------------------------------

(defn nni
  "Encode a NonNegativeInteger. Length is one of 1, 2, 4, or 8 octets;
  NDNts rejects any other length, so 3600000 must be 4 octets."
  ^bytes [n]
  (let [n (long n)
        len (cond
              (neg? n) (throw (IllegalArgumentException. "negative NNI"))
              (< n 256) 1
              (< n 65536) 2
              (< n 4294967296) 4
              :else 8)
        out (byte-array len)]
    (dotimes [i len]
      (aset out (- len 1 i)
            (unchecked-byte (bit-and (bit-shift-right n (* 8 i)) 0xff))))
    out))

(defn nni->long
  "Decode an NNI byte array into a long."
  [^bytes b]
  (when-not (#{1 2 4 8} (alength b))
    (throw (IllegalArgumentException. (str "NNI must be 1, 2, 4, or 8 octets, got " (alength b)))))
  (reduce (fn [acc x] (+ (bit-shift-left acc 8) (bit-and x 0xff)))
          0 b))
