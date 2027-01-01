(ns spike.producer
  "The Day 4 spike producer, rebuilt on the icn-clj library.
  Serves /spike/clj with Ed25519-signed Data, a self-signed certificate under
  /spike/clj/KEY/<kid>/self, and a /spike/clj/latest discovery record."
  (:require [clojure.string :as str]
            [icn-clj.lp :as lp]
            [icn-clj.name :as name]
            [icn-clj.packet :as pkt]
            [icn-clj.security :as sec]
            [icn-clj.cert :as cert]
            [icn-clj.tlv :as tlv]
            [icn-clj.face.udp :as udp]))

(def VERSION (str "v" (System/currentTimeMillis)))

(defn- name=? [components uri]
  (let [uri-comps (name/from-uri uri)]
    (and (= (count components) (count uri-comps))
         (name/prefix-of? uri-comps components))))

(defn- app-data? [components]
  ;; Application data lives under /spike/clj but NOT under KEY or latest.
  (and (name/prefix-of? (name/from-uri "/spike/clj") components)
       (not (name/prefix-of? (name/from-uri "/spike/clj/KEY") components))
       (not (name=? components "/spike/clj/latest"))))

(defn- response-name [interest-name]
  (if (> (count interest-name) 2)
    interest-name
    (name/from-uri (str "/spike/clj/" VERSION))))

(defn- build-handler [key-state]
  (let [kn (sec/key-name ["spike" "clj"] (:pub-bytes key-state))
        cn (cert/self-cert-name kn VERSION)
        cert-prefix (name/append kn "self")
        app-signer (sec/signer key-state kn)
        cert-data (cert/self-signed-cert {:key-state key-state
                                          :key-name kn
                                          :version VERSION})
        latest-data (pkt/build-data
                     {:name (name/from-uri "/spike/clj/latest")
                      :meta {:freshness 60000}
                      :content VERSION
                      :signer app-signer})]
    (fn [{:keys [name]}]
      (cond
        ;; Certificate: /spike/clj/KEY/<kid>/self[/<version>]
        (name/prefix-of? cert-prefix name)
        {:data cert-data :label (str (name/uri cn) " (cert)")}

        ;; Discovery: /spike/clj/latest -> current version
        (name=? name "/spike/clj/latest")
        {:data latest-data :label "/spike/clj/latest (version pointer)"}

        ;; Application data
        (app-data? name)
        (let [rname (response-name name)]
          {:data (pkt/build-data
                  {:name rname
                   :meta {:freshness 60000}
                   :content (str "hello from Clojure over NDN\n"
                                 "version=" VERSION "\n"
                                 "interest=/" (name/uri name) "\n")
                   :signer app-signer})
           :label (str (name/uri rname))})))))

(defn -main [& args]
  (let [port (if-let [p (first args)]
               (Integer/parseInt p)
               17373)
        key-state (sec/load-key "ndn-key.edn")
        kn (sec/key-name ["spike" "clj"] (:pub-bytes key-state))
        cn (cert/self-cert-name kn VERSION)
        handler (build-handler key-state)
        socket (udp/open port)]
    (println (str "Clojure NDN producer (icn-clj) listening on udp4://127.0.0.1:" port))
    (println (str "Serving /spike/clj, version " VERSION))
    (println (str "KeyName " (name/uri kn)))
    (println (str "CertName " (name/uri cn)))
    (println (str "PublicKey " (tlv/bytes->hex (:pub-bytes key-state))))
    (flush)
    (loop []
      (let [{:keys [payload host port]} (udp/receive! socket)]
        (try
          (when-let [interest (pkt/parse-interest (lp/unwrap payload))]
            (println (str ">I " (name/uri (:name interest))
                          (when (:can-be-prefix? interest) " (CanBePrefix)")))
            (flush)
            (when-let [{:keys [data label]} (handler interest)]
              (println (str "<D " label " " (alength data) " bytes"))
              (flush)
              (udp/send! socket data host port)))
          (catch Exception e
            (println (str "error: " (.getMessage e)))
            (flush)))
        (recur)))))
