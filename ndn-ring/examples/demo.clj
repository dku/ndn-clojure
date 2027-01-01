(ns demo
  "ndn-ring demo: one Reitit route table served over HTTP (Jetty) and over
  NDN (UDP face + NDNd route). Start via demo.sh."
  (:require [reitit.core :as r]
            [reitit.ring :as ring]
            [ring.adapter.jetty :as jetty]
            [ndn-ring.core :as adapter]
            [icn-clj.name :as name]
            [icn-clj.security :as sec]
            [icn-clj.cert :as cert]
            [icn-clj.face.udp :as udp]
            [icn-clj.producer :as producer]
            [icn-clj.tlv :as tlv])
  (:import [java.util.concurrent.atomic AtomicInteger]))

(def notes (atom {"1" "buy milk" "2" "write the paper"}))
(def next-id (AtomicInteger. 3))
(def base ["spike" "ring"])

(defn list-notes [_]
  {:status 200
   :body (pr-str (into (sorted-map) @notes))
   :freshness 1000})

(defn get-note [{:keys [path-params]}]
  (if-let [n (get @notes (:id path-params))]
    {:status 200 :body n :freshness 60000}
    {:status 404 :body "not found" :freshness 1000}))

(defn post-note [{:keys [body]}]
  (let [id (str (.getAndIncrement next-id))
        text (if (bytes? body) (tlv/utf8-str body) (str body))]
    (swap! notes assoc id text)
    {:status 201 :body (str "/api/notes/" id) :freshness 0}))

(def routes
  [["/api/notes" {:get {:handler list-notes}
                  :post {:handler post-note}}]
   ["/api/notes/:id" {:get {:handler get-note}}]])

;; :compile keeps the route data as the match result, which is what
;; reitit.ring/ring-handler's method dispatch ((-> result :get :handler))
;; expects. ndn-ring.core reads :data, so it works either way.
(def router
  (r/router routes {:compile (fn [[_ data] _] data)}))

(def cert-version "v1")

(defn -main [& args]
  (let [port (if-let [p (first args)] (Integer/parseInt p) 17375)
        key-state (sec/load-key "demo-key.edn")
        kn (sec/key-name base (:pub-bytes key-state))
        signer (sec/signer key-state kn)
        cert-data (cert/self-signed-cert {:key-state key-state
                                          :key-name kn
                                          :version cert-version})
        inner (adapter/ndn-handler {:router router :base base :signer signer})
        ;; Serve the self-signed certificate for the trust bootstrap
        ;; (used by the re-frame demo's :trust mode).
        ndn (fn [interest]
              (if (name/prefix-of? (name/append kn "self") (:name interest))
                cert-data
                (inner interest)))
        http (ring/ring-handler router
                                (fn [_] {:status 404 :body "not found"}))
        socket (udp/open port)]
    (println (str "ndn-ring demo: KeyName " (name/uri kn)))
    (println (str "ndn-ring demo: PublicKey " (tlv/bytes->hex (:pub-bytes key-state))))
    (println (str "ndn-ring demo: CertName " (name/uri (cert/self-cert-name kn cert-version))))
    (println (str "ndn-ring demo: NDN face udp4://127.0.0.1:" port " (route /spike/ring via demo.sh)"))
    (println "ndn-ring demo: HTTP on http://127.0.0.1:18082")
    (flush)
    (future (jetty/run-jetty http {:port 18082 :join? false}))
    (producer/serve! socket ndn)))
