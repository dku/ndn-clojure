(ns clj-ndn.trust
  "Trust policies: validate a Data packet's signature chain from the signer's
  certificate up to a pinned trust anchor.

  Conventions (NDN Packet Format Spec v0.3 + certificate format):
  - a certificate is Data named <key>/<issuer-id>/<version> with
    ContentType KEY(2), content = SPKI DER, optional MetaInfo ValidityPeriod
  - an issuer-signed cert's KeyLocator is the issuer CERTIFICATE's name; a
    self-signed cert's KeyLocator is its own KEY name
  - a trust anchor is pinned by its ROOT KEY name; the chain ends at a
    self-signed certificate for a key in the anchor set

  The chain verifier fetches certificates itself, so it needs consumer fetch
  options (:socket :host :port or :face)."
  (:require [clj-ndn.cert :as cert]
            [clj-ndn.consumer :as consumer]
            [clj-ndn.packet :as pkt]
            [clj-ndn.name :as name]
            [clj-ndn.security :as sec])
  (:import [java.time Instant LocalDateTime ZoneOffset]
           [java.time.format DateTimeFormatter]))

(def iso-fmt (DateTimeFormatter/ofPattern "uuuuMMdd'T'HHmmss"))

(defn iso->instant
  "Parse an ISO 8601 compact time string (UTC) into an Instant, or nil."
  ^Instant [s]
  (when s
    (try
      (.toInstant (LocalDateTime/parse (str s) iso-fmt) ZoneOffset/UTC)
      (catch Exception _ nil))))

(defn validity-ok?
  "True when `now` falls inside the ValidityPeriod (missing bounds are open)."
  [{:keys [not-before not-after]} ^Instant now]
  (and (or (nil? not-before) (not (.isBefore now (iso->instant not-before))))
       (or (nil? not-after) (not (.isAfter now (iso->instant not-after))))))

(defn- fetch-cert!
  [fetch cache cert-name-uri]
  (or (get @cache cert-name-uri)
      (let [interest (pkt/encode-interest
                      {:name (name/from-uri cert-name-uri)})
            {:keys [parsed]} (consumer/fetch! (assoc fetch :interest interest))]
        (swap! cache assoc cert-name-uri parsed)
        parsed)))

(defn- validate-cert!
  "Structural checks on a parsed certificate Data. Throws on violation."
  [{:keys [name meta] :as parsed} now]
  (when (not= cert/CONTENT-TYPE-KEY (:content-type meta))
    (throw (ex-info "not a certificate: ContentType is not KEY(2)"
                    {:name (name/uri name)})))
  (when-not (validity-ok? (:validity meta) now)
    (throw (ex-info "certificate outside its validity period"
                    {:name (name/uri name)
                     :validity (:validity meta)})))
  (when (nil? (:content parsed))
    (throw (ex-info "certificate has no content" {:name (name/uri name)})))
  parsed)

(defn- walk-chain
  "Fetch certificates from the leaf (signer of the Data) up to a self-signed
  root. Returns {:certs [leaf ... root] :root-key-name uri}."
  [fetch cache leaf-cert-name-uri max-depth now]
  (loop [cert-name leaf-cert-name-uri
         depth 0
         certs []]
    (when (> depth max-depth)
      (throw (ex-info "certificate chain too deep"
                      {:depth depth :name cert-name})))
    (let [parsed (validate-cert! (fetch-cert! fetch cache cert-name) now)
          {:keys [name sig-info]} parsed
          key-locator (:key-locator sig-info)
          subject-key-name (vec (drop-last 2 name))
          self-signed? (and key-locator
                            (= (name/uri key-locator)
                               (name/uri subject-key-name)))]
      (if self-signed?
        {:certs (conj certs parsed)
         :root-key-name (name/uri subject-key-name)}
        (if (nil? key-locator)
          (throw (ex-info "certificate has no KeyLocator"
                          {:name (name/uri name)}))
          (recur (name/uri key-locator) (inc depth) (conj certs parsed)))))))

(defn- verify-cert-chain!
  "Verify each certificate's signature with its issuer's key: cert i is
  signed with the content key of cert i+1; the root (self-signed) verifies
  with its own content key. Returns the leaf certificate's raw public key."
  [certs root-key-name]
  (let [n (count certs)
        keys (mapv #(sec/raw-public (:content %)) certs)]
    (dotimes [i n]
      (let [cert-parsed (nth certs i)
            verify-key (if (= i (dec n))
                         (keys (dec n))
                         (keys (inc i)))]
        (when-not (sec/ed25519-verify verify-key
                                      (:signed-portion cert-parsed)
                                      (:sig-value cert-parsed))
          (throw (ex-info "certificate signature invalid"
                          {:name (name/uri (:name cert-parsed))})))))
    (keys 0)))

(defn chain-verifier
  "Build a (fn [parsed-data] bool) that verifies the Data's signature with
  the signer's certificate and walks the chain to a pinned anchor.

  opts:
    :anchors     set of root KEY name URIs (e.g. #{\"/site/KEY/3f2a...\"})
    :fetch       consumer options for certificate fetching: {:socket :host
                 :port :retx :timeout-ms} or {:face ...}
    :max-depth   chain length limit (default 4)
    :now         Instant to check validity against (default now)
    :cache       atom {} for certificate caching (default fresh per call)
    :last-error  atom; receives the failure ex-info for diagnostics

  Returns false (never throws) on any failure, so consumers treat it like
  any other rejected Data."
  [{:keys [anchors fetch max-depth now cache last-error]
    :or {max-depth 4}}]
  (let [cache (or cache (atom {}))
        now (or now (Instant/now))]
    (fn [parsed]
      (try
        (let [key-locator (get-in parsed [:sig-info :key-locator])]
          (when (nil? key-locator)
            (throw (ex-info "Data has no KeyLocator" {})))
          (let [{:keys [certs root-key-name]}
                (walk-chain fetch cache (name/uri key-locator) max-depth now)]
            (when-not (contains? anchors root-key-name)
              (throw (ex-info "root key is not a trusted anchor"
                              {:root root-key-name})))
            (let [leaf-key (verify-cert-chain! certs root-key-name)]
              (sec/ed25519-verify leaf-key
                                  (:signed-portion parsed)
                                  (:sig-value parsed)))))
        (catch Exception e
          (when last-error (reset! last-error e))
          false)))))
