(ns clj-ndn.trust-test
  (:require [clojure.test :refer [deftest is testing]]
            [clj-ndn.face.udp :as udp]
            [clj-ndn.producer :as producer]
            [clj-ndn.consumer :as consumer]
            [clj-ndn.cert :as cert]
            [clj-ndn.trust :as trust]
            [clj-ndn.packet :as pkt]
            [clj-ndn.name :as name]
            [clj-ndn.security :as sec]
            [clj-ndn.tlv :as tlv])
  (:import [java.time Duration Instant ZoneOffset]
           [java.time.format DateTimeFormatter]))

(def iso-fmt (DateTimeFormatter/ofPattern "uuuuMMdd'T'HHmmss"))

(defn iso-delta
  "ISO 8601 compact timestamp now +/- days (UTC)."
  [days]
  (-> (Instant/now)
      (.plus (Duration/ofDays days))
      (.atZone ZoneOffset/UTC)
      (.format iso-fmt)))

(defn valid-validity []
  {:not-before (iso-delta -1) :not-after (iso-delta 1)})

(defn serve! [psock handler]
  (future
    (.setSoTimeout ^java.net.DatagramSocket psock 1500)
    (try
      (loop []
        (let [recv (try
                     (udp/receive! psock)
                     (catch java.net.SocketTimeoutException _ nil))]
          (when recv
            (when-let [data (producer/handle-interest handler (:payload recv))]
              (udp/send! psock data (:host recv) (:port recv)))
            (recur))))
      (finally (udp/close! psock)))))

;; ---------------------------------------------------------------------------
;; chain fixtures
;; ---------------------------------------------------------------------------

(defn make-fixture
  "root -> site -> leaf, with the given validities for site and leaf certs.
  Returns the whole setup."
  [{:keys [site-validity leaf-validity]}]
  (let [root-ks (sec/generate-key)
        root-kn (sec/key-name ["site"] (:pub-bytes root-ks))
        root-cert (cert/self-signed-cert {:key-state root-ks
                                          :key-name root-kn
                                          :version "v1"
                                          :validity (valid-validity)})
        root-cn (cert/self-cert-name root-kn "v1")
        site-ks (sec/generate-key)
        site-kn (sec/key-name ["site" "site"] (:pub-bytes site-ks))
        site-cert (cert/issue-cert {:subject-state site-ks
                                    :subject-key-name site-kn
                                    :issuer-state root-ks
                                    :issuer-cert-name root-cn
                                    :issuer-id "NA"
                                    :version "v1"
                                    :validity (or site-validity (valid-validity))})
        site-cn (cert/cert-name site-kn "NA" "v1")
        leaf-ks (sec/generate-key)
        leaf-kn (sec/key-name ["site" "app"] (:pub-bytes leaf-ks))
        leaf-cert (cert/issue-cert {:subject-state leaf-ks
                                    :subject-key-name leaf-kn
                                    :issuer-state site-ks
                                    :issuer-cert-name site-cn
                                    :issuer-id "NA"
                                    :version "v1"
                                    :validity (or leaf-validity (valid-validity))})
        leaf-cn (cert/cert-name leaf-kn "NA" "v1")
        app-data (pkt/build-data {:name (name/from-uri "/site/app/data/1")
                                  :meta {:freshness 60000}
                                  :content "hello over a chain"
                                  :signer (sec/signer leaf-ks leaf-cn)})]
    {:root-ks root-ks :root-kn root-kn :root-cert root-cert :root-cn root-cn
     :site-ks site-ks :site-kn site-kn :site-cert site-cert :site-cn site-cn
     :leaf-ks leaf-ks :leaf-kn leaf-kn :leaf-cert leaf-cert :leaf-cn leaf-cn
     :app-data app-data}))

(defn fixture-handler [{:keys [root-cert site-cert leaf-cert app-data]
                         :as f}]
  (let [by-uri {(name/uri (cert/self-cert-name (:root-kn f) "v1")) root-cert
                (name/uri (:site-cn f)) site-cert
                (name/uri (:leaf-cn f)) leaf-cert
                "/site/app/data/1" app-data}]
    (fn [{:keys [name]}]
      (get by-uri (name/uri name)))))

(defn- run-verify
  "Serve the fixture, fetch the app Data with a chain verifier, return
  {:content string-or-nil :error ex-info-or-nil}."
  [fixture anchors]
  (let [handler (fixture-handler fixture)
        psock (udp/open 0)
        pport (udp/port psock)
        server (serve! psock handler)
        csock (udp/open 0)
        last-error (atom nil)
        verifier (trust/chain-verifier
                  {:anchors anchors
                   :fetch {:socket csock :host "127.0.0.1" :port pport
                           :retx 0 :timeout-ms 300}
                   :last-error last-error})]
    (try
      (let [interest (pkt/encode-interest {:name (name/from-uri "/site/app/data/1")})]
        (try
          (let [{:keys [parsed]} (consumer/fetch! {:socket csock
                                                   :host "127.0.0.1"
                                                   :port pport
                                                   :interest interest
                                                   :retx 0
                                                   :timeout-ms 400
                                                   :verifier verifier})]
            {:content (tlv/utf8-str (:content parsed)) :error nil})
          (catch Exception e
            {:content nil :error e :last-error @last-error})))
      (finally
        (deref server 3000 nil)
        (udp/close! csock)))))

;; ---------------------------------------------------------------------------
;; tests
;; ---------------------------------------------------------------------------

(deftest validity-period-roundtrip
  (let [key (sec/generate-key)
        signer (sec/signer key (sec/key-name ["a"] (:pub-bytes key)))
        v {:not-before "20261231T120000" :not-after "20271231T120000"}
        data (pkt/build-data {:name (name/from-uri "/a/b")
                              :meta {:validity v}
                              :content "x"
                              :signer signer})
        parsed (pkt/parse-data data)]
    (is (= v (:validity (:meta parsed))))))

(deftest parse-cert-structure
  (let [ks (sec/generate-key)
        kn (sec/key-name ["site"] (:pub-bytes ks))
        cert-data (cert/self-signed-cert {:key-state ks :key-name kn
                                          :version "v1"
                                          :validity (valid-validity)})
        parsed (cert/parse-cert (pkt/parse-data cert-data))]
    (is (= (name/uri kn) (name/uri (:key-name parsed))))
    (is (= "self" (:issuer-id parsed)))
    (is (= "v1" (:version parsed)))
    (is (java.util.Arrays/equals (:spki ks) (:spki parsed)))
    (is (some? (:validity parsed)))))

(deftest valid-chain-accepted
  (let [f (make-fixture {})
        anchors #{(name/uri (:root-kn f))}
        result (run-verify f anchors)]
    (is (= "hello over a chain" (:content result)))
    (is (nil? (:error result)))))

(deftest expired-site-cert-rejected
  (let [f (make-fixture {:site-validity {:not-before (iso-delta -2)
                                         :not-after (iso-delta -1)}})
        result (run-verify f #{(name/uri (:root-kn f))})]
    (is (nil? (:content result)))
    (is (re-find #"validity" (str (:last-error result))))))

(deftest not-yet-valid-leaf-rejected
  (let [f (make-fixture {:leaf-validity {:not-before (iso-delta 1)
                                         :not-after (iso-delta 2)}})
        result (run-verify f #{(name/uri (:root-kn f))})]
    (is (nil? (:content result)))
    (is (re-find #"validity" (str (:last-error result))))))

(deftest untrusted-root-rejected
  (let [f (make-fixture {})
        result (run-verify f #{"/site/KEY/deadbeef"})]
    (is (nil? (:content result)))
    (is (re-find #"anchor" (str (:last-error result))))))

(deftest chain-depth-limit
  ;; leaf cert points at itself as issuer (issuer-id NA, KL = own cert name):
  ;; an infinite chain, which the depth limit must stop
  (let [f (make-fixture {})
        leaf-ks (:leaf-ks f)
        leaf-kn (:leaf-kn f)
        leaf-cn (cert/cert-name leaf-kn "NA" "v1")
        looped (cert/issue-cert {:subject-state leaf-ks
                                 :subject-key-name leaf-kn
                                 :issuer-state leaf-ks
                                 :issuer-cert-name leaf-cn
                                 :issuer-id "NA"
                                 :version "v1"
                                 :validity (valid-validity)})
        handler (let [base (fixture-handler f)]
                  (fn [{:keys [name]}]
                    (if (= (name/uri name) (name/uri leaf-cn))
                      looped
                      (base {:name name}))))
        psock (udp/open 0)
        pport (udp/port psock)
        server (serve! psock handler)
        csock (udp/open 0)
        last-error (atom nil)
        verifier (trust/chain-verifier
                  {:anchors #{(name/uri (:root-kn f))}
                   :fetch {:socket csock :host "127.0.0.1" :port pport
                           :retx 0 :timeout-ms 300}
                   :max-depth 4
                   :last-error last-error})]
    (try
      (is (false?
           (verifier (pkt/parse-data (:app-data f)))))
      (is (re-find #"too deep" (str @last-error)))
      (finally
        (deref server 3000 nil)
        (udp/close! csock)))))

(deftest wrong-key-data-rejected
  ;; app Data signed by a key that is NOT in the chain
  (let [f (make-fixture {})
        rogue (sec/generate-key)
        rogue-cn (cert/cert-name (sec/key-name ["rogue"] (:pub-bytes rogue))
                                 "self" "v1")
        bad-data (pkt/build-data {:name (name/from-uri "/site/app/data/1")
                                  :meta {:freshness 60000}
                                  :content "rogue"
                                  :signer (sec/signer rogue rogue-cn)})
        handler (let [base (fixture-handler f)]
                  (fn [{:keys [name]}]
                    (if (= (name/uri name) "/site/app/data/1")
                      bad-data
                      (base {:name name}))))
        psock (udp/open 0)
        pport (udp/port psock)
        server (serve! psock handler)
        csock (udp/open 0)
        last-error (atom nil)
        verifier (trust/chain-verifier
                  {:anchors #{(name/uri (:root-kn f))}
                   :fetch {:socket csock :host "127.0.0.1" :port pport
                           :retx 0 :timeout-ms 300}
                   :last-error last-error})]
    (try
      (is (false? (verifier (pkt/parse-data bad-data))))
      (is (re-find #"timed out|no KeyLocator|fetch" (str @last-error))
          "rogue cert cannot be fetched/resolved")
      (finally
        (deref server 3000 nil)
        (udp/close! csock)))))
