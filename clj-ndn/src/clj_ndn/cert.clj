(ns clj-ndn.cert
  "NDN certificates.

  Certificate name: <key-name>/<issuer-id>/<version>; the special issuer-id
  \"self\" marks a self-signed certificate. MetaInfo ContentType = KEY(2),
  MetaInfo ValidityPeriod carries NotBefore/NotAfter (ISO 8601 compact),
  content = the subject's SPKI DER. KeyLocator of the signature: the signer's
  CERTIFICATE name for issuer-signed certs, the subject KEY name for
  self-signed certs (NDN Packet Format Spec v0.3)."
  (:require [clj-ndn.name :as name]
            [clj-ndn.packet :as pkt]
            [clj-ndn.security :as sec]))

(def CONTENT-TYPE-KEY 2)
(def SELF "self")
(def NA "NA")

(defn cert-name
  "The certificate name <key-name>/<issuer-id>/<version>."
  [key-name issuer-id version]
  (name/append key-name issuer-id version))

(defn self-cert-name
  "The self-signed certificate name <key-name>/self/<version>."
  [key-name version]
  (cert-name key-name SELF version))

(defn self-signed-cert
  "Build a self-signed certificate for the given key.
    :key-state  from security/load-key or security/generate-key
    :key-name   the key's NDN name (namespace + KEY + key-id)
    :version    version string component
    :validity   optional {:not-before iso :not-after iso}
  Returns the encoded certificate Data."
  ^bytes [{:keys [key-state key-name version validity]}]
  (let [cn (self-cert-name key-name version)]
    (pkt/build-data
     {:name cn
      :meta {:content-type CONTENT-TYPE-KEY :freshness 3600000
             :validity validity}
      :content (:spki key-state)
      :signer (sec/signer key-state key-name)})))

(defn issue-cert
  "Issue a certificate for the subject key, signed by the issuer key.

    :subject-state   the subject's key-state
    :subject-key-name  the subject key's NDN name
    :issuer-state    the issuer's key-state
    :issuer-cert-name  the issuer CERTIFICATE's name (goes into KeyLocator)
    :issuer-id       e.g. \"NA\" (any component except \"self\")
    :version         version component
    :validity        optional {:not-before iso :not-after iso}

  Returns the encoded certificate Data named
  <subject-key-name>/<issuer-id>/<version>."
  ^bytes [{:keys [subject-state subject-key-name issuer-state issuer-cert-name
                  issuer-id version validity]}]
  (when (= SELF issuer-id)
    (throw (ex-info "issuer-id 'self' is reserved for self-signed certs"
                    {:issuer-id issuer-id})))
  (pkt/build-data
   {:name (cert-name subject-key-name issuer-id version)
    :meta {:content-type CONTENT-TYPE-KEY :freshness 3600000
           :validity validity}
    :content (:spki subject-state)
    :signer (sec/signer issuer-state issuer-cert-name)}))

(defn parse-cert
  "Decode a certificate Data into
  {:key-name components, :issuer-id string, :version string, :spki bytes,
   :validity map, :key-locator components (the signer's cert/key name),
   :signed-portion bytes, :sig-value bytes}."
  [{:keys [name content meta sig-info signed-portion sig-value]}]
  (let [n (count name)]
    (when (< n 3)
      (throw (ex-info "certificate name must be <key>/<issuer-id>/<version>"
                      {:name name})))
    {:key-name (vec (drop-last 2 name))
     :issuer-id (name/component-at name (- n 2))
     :version (name/component-at name (dec n))
     :spki content
     :validity (:validity meta)
     :key-locator (:key-locator sig-info)
     :signed-portion signed-portion
     :sig-value sig-value}))
