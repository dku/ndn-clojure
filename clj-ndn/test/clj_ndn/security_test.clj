(ns clj-ndn.security-test
  (:require [clojure.test :refer [deftest is testing]]
            [clj-ndn.security :as sec]
            [clj-ndn.tlv :as tlv])
  (:import [java.io File]))

(deftest keygen-and-sign
  (let [key (sec/generate-key)
        data (tlv/utf8 "signed payload")
        sig (sec/ed25519-sign (:priv key) data)]
    (is (= 32 (alength (:pub-bytes key))))
    (is (= 44 (alength (:spki key))))
    (is (= 64 (alength sig)))
    (is (sec/ed25519-verify (:pub-bytes key) data sig))
    (is (sec/ed25519-verify (:spki key) data sig))
    (testing "tampered data fails"
      (let [bad (byte-array data)]
        (aset bad 0 (unchecked-byte (bit-xor (aget bad 0) 1)))
        (is (not (sec/ed25519-verify (:pub-bytes key) bad sig)))))))

(deftest key-persistence
  (let [path (str (File/createTempFile "clj-ndn-key" ".edn"))
        key (sec/generate-key)
        _ (sec/save-key! key path)
        loaded (sec/load-key path)]
    (is (= (tlv/bytes->hex (:pub-bytes key))
           (tlv/bytes->hex (:pub-bytes loaded))))
    (is (= (tlv/bytes->hex (:spki key))
           (tlv/bytes->hex (:spki loaded))))
    (.delete (File. path))))

(deftest key-id-and-name
  (let [key (sec/generate-key)
        kid (sec/key-id (:pub-bytes key))
        kn (sec/key-name ["spike" "clj"] (:pub-bytes key))]
    (is (= 8 (count kid)))
    (is (= ["spike" "clj" "KEY" kid] (vec kn)))))

(deftest signer-encodes-key-locator
  (let [key (sec/generate-key)
        s (sec/signer key ["spike" "clj" "KEY" (sec/key-id (:pub-bytes key))])
        {:keys [sig-info sig-value]} (s (tlv/utf8 "base"))]
    (is (= 22 (:type (tlv/read-tlv sig-info 0))))
    (is (= 23 (:type (tlv/read-tlv sig-value 0))))
    ;; signed portion = base + sig-info; verify it
    (is (sec/ed25519-verify (:pub-bytes key)
                            (tlv/cat-bytes (tlv/utf8 "base") sig-info)
                            (let [{:keys [value]} (tlv/read-tlv sig-value 0)] value)))))
