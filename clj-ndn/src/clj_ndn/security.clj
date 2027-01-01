(ns clj-ndn.security
  "Ed25519 keys, signatures, and NDN SignatureInfo/SignatureValue encoding.
  SignatureType 5 (Ed25519); the signed portion is the caller's decision
  (packet/build-data passes Name+MetaInfo+Content; the signer appends
  SignatureInfo to it before signing, per the NDN spec)."
  (:require [clj-ndn.tlv :as tlv]
            [clj-ndn.name :as name]
            [clj-ndn.packet :as pkt]
            [clojure.java.io :as io])
  (:import [java.io File]
           [java.security KeyFactory KeyPairGenerator MessageDigest
            PrivateKey PublicKey Signature]
           [java.security.spec PKCS8EncodedKeySpec X509EncodedKeySpec]))

(def SIG-TYPE-ED25519 5)

(defn generate-key
  "Generate an Ed25519 keypair. Returns {:priv PrivateKey, :pub-bytes raw
  32-byte public key, :spki SPKI DER}."
  []
  (let [kp (.generateKeyPair (KeyPairGenerator/getInstance "Ed25519"))
        spki (.getEncoded (.getPublic kp))
        raw (java.util.Arrays/copyOfRange spki (- (alength spki) 32) (alength spki))]
    {:priv (.getPrivate kp)
     :pub-bytes raw
     :spki spki}))

(defn raw-public
  "Extract the raw 32-byte Ed25519 public key from an SPKI DER encoding."
  ^bytes [^bytes spki]
  (java.util.Arrays/copyOfRange spki (- (alength spki) 32) (alength spki)))

(defn spki->public
  "Reconstruct a PublicKey from SPKI DER bytes."
  [^bytes spki]
  (.generatePublic (KeyFactory/getInstance "Ed25519")
                   (X509EncodedKeySpec. spki)))

(defn spki-from-raw
  "Wrap a raw 32-byte Ed25519 public key into its SPKI DER encoding."
  ^bytes [^bytes raw]
  (tlv/cat-bytes (tlv/hex->bytes "302a300506032b6570032100") raw))

(defn save-key!
  "Persist a key map to an EDN file: {:pub hex, :priv hex (PKCS#8), :spki hex}."
  [key-map path]
  (spit (io/file path)
        (pr-str {:pub (tlv/bytes->hex (:pub-bytes key-map))
                 :priv (tlv/bytes->hex (.getEncoded ^PrivateKey (:priv key-map)))
                 :spki (tlv/bytes->hex (:spki key-map))})))

(defn load-key
  "Load a persisted key map, or generate and save one when missing."
  [path]
  (let [f (io/file path)]
    (if (.exists f)
      (let [{:keys [pub priv spki]} (read-string (slurp f))
            priv-key (.generatePrivate
                      (KeyFactory/getInstance "Ed25519")
                      (PKCS8EncodedKeySpec. (tlv/hex->bytes priv)))
            pub-bytes (tlv/hex->bytes pub)
            spki-bytes (if spki
                         (tlv/hex->bytes spki)
                         (spki-from-raw pub-bytes))]
        {:priv priv-key :pub-bytes pub-bytes :spki spki-bytes})
      (let [key (generate-key)]
        (save-key! key path)
        key))))

(defn ed25519-sign
  "Raw 64-byte Ed25519 signature."
  ^bytes [^PrivateKey priv ^bytes data]
  (let [sig (Signature/getInstance "Ed25519")]
    (.initSign sig priv)
    (.update sig data)
    (.sign sig)))

(defn ed25519-verify
  "Verify a raw Ed25519 signature against pub-bytes (raw 32 bytes or SPKI)."
  [^bytes pub-bytes ^bytes data ^bytes sig]
  (let [spki (if (= 32 (alength pub-bytes))
               (spki-from-raw pub-bytes)
               pub-bytes)
        sig-obj (Signature/getInstance "Ed25519")]
    (.initVerify sig-obj (spki->public spki))
    (.update sig-obj data)
    (.verify sig-obj sig)))

(defn key-id
  "The 8-hex-digit key id: first 8 hex of SHA-256 of the public key."
  [^bytes pub-bytes]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (subs (tlv/bytes->hex (.digest md pub-bytes)) 0 8)))

(defn key-name
  "NDN key name: namespace + \"KEY\" + key-id."
  [namespace ^bytes pub-bytes]
  (conj (vec namespace) "KEY" (key-id pub-bytes)))

(defn signer
  "Build a signer for packet/build-data. key-locator-name is the name to put
  in the KeyLocator (the key name for ordinary Data, the certificate name for
  a self-signed certificate). Returns
  (fn [base-signed] {:sig-info bytes :sig-value bytes}) where base-signed is
  Name+MetaInfo+Content; the function appends SignatureInfo and signs the
  whole thing."
  [{:keys [priv]} key-locator-name]
  (fn [base-signed]
    (let [sig-info (tlv/tlv pkt/SIG-INFO
                            (tlv/cat-bytes
                             (tlv/tlv pkt/SIG-TYPE (tlv/nni SIG-TYPE-ED25519))
                             (tlv/tlv pkt/KEY-LOCATOR (name/encode key-locator-name))))
          sig-value (tlv/tlv pkt/SIG-VALUE
                             (ed25519-sign priv (tlv/cat-bytes base-signed sig-info)))]
      {:sig-info sig-info :sig-value sig-value})))
