(ns corkboard.server
  "The server side of Corkboard.

  Storage, routes, signing and the two serving loops. The route table is
  compiled once and served twice: over NDN (UDP face through the forwarder)
  and over HTTP (Jetty) by ndn-ring's adapter. Every write goes through the
  SHARED validator corkboard.model/validate-note, the same function the
  client runs in the compose form."
  (:require [corkboard.model :as model]
            [ndn-ring.core :as adapter]
            [reitit.core :as r]
            [reitit.ring :as ring]
            [ring.adapter.jetty :as jetty]
            [icn-clj.face.udp :as udp]
            [icn-clj.producer :as producer]
            [icn-clj.security :as sec]
            [icn-clj.cert :as cert]
            [icn-clj.name :as name]
            [clojure.data.json :as json])
  (:import [java.io File InputStream]))

(def notes
  "The store: seeded with three notes across two topics."
  (atom [{:id 1 :topic "prog3" :author "dku" :ts "2027-01-02 09:15"
          :title "Assignment 3 is online"
          :body "The exercise sheet and the starter code are on the course page. Office hours Friday 14:00-15:00."}
         {:id 2 :topic "prog3" :author "stud" :ts "2027-01-02 10:02"
          :title "Room change on Thursday"
          :body "The Thursday lecture moves to room G 3.02 for this week only."}
         {:id 3 :topic "seminar" :author "dku" :ts "2027-01-02 11:30"
          :title "Seminar kickoff"
          :body "First seminar session Monday 12:00. Topics: naming and synchronization in ICN."}]))

;; ---------------------------------------------------------------------------
;; request decoding: HTTP and NDN arrive with different body types
;; ---------------------------------------------------------------------------

(defn- json-body
  "Normalize the request body: bytes over NDN (ApplicationParameters),
  InputStream or string over HTTP."
  [request]
  (let [b (:body request)]
    (cond
      (bytes? b) (String. ^bytes b "UTF-8")
      (instance? InputStream b) (slurp b)
      (string? b) b
      :else "")))

;; ---------------------------------------------------------------------------
;; route handlers: plain functions of a Ring-shaped request map
;; ---------------------------------------------------------------------------

(defn index-handler
  [_]
  {:body (model/json-str
          {"topics" (mapv (fn [t]
                            {"topic" t
                             "count" (count (filter #(= t (:topic %)) @notes))})
                          model/topics)})
   :freshness 1000})

(defn topic-handler
  [{:keys [path-params]}]
  (let [topic (:topic path-params)
        ns (filter #(= topic (:topic %)) @notes)]
    (if (some #(= topic (:topic %)) @notes)
      {:body (model/json-str
              {"topic" topic
               "notes" (mapv (fn [n] (select-keys n [:id :topic :author :ts :title :body]))
                             (sort-by :id ns))})
       :freshness 1000}
      {:body (model/json-str {"error" (str "no such topic: " topic)})
       :freshness 0})))

(defn post-handler
  [request]
  (let [parsed (try (json/read-str (json-body request) :key-fn keyword)
                    (catch Exception _ {}))
        result (model/validate-note parsed)]          ; THE SHARED VALIDATOR
    (if-let [errors (:errors result)]
      {:body (model/json-str {"ok" false "errors" errors})
       :freshness 0}
      (let [note (assoc (:ok result)
                        :id (System/currentTimeMillis)
                        :ts (model/now-ts))]
        (swap! notes conj note)
        (println (str "posted #" (:id note) " to /" (:topic note)
                      ": " (:title note)))
        (flush)
        {:body (model/json-str {"ok" true "id" (:id note)})
         :freshness 0}))))

(def routes
  [["/"        {:get {:handler index-handler}}]
   ["/:topic"  {:get {:handler topic-handler}
                :post {:handler post-handler}}]])

(def router
  (r/router routes {:compile (fn [[_ data] _] data)}))

;; ---------------------------------------------------------------------------
;; main: one route table, two transports
;; ---------------------------------------------------------------------------

(defn -main
  [& args]
  (let [udp-port (if-let [p (first args)] (Integer/parseInt p) 17380)
        http-port 18083
        key-file (File. "cork-key.edn")
        key-state (if (.exists key-file)
                    (sec/load-key (.getPath key-file))
                    (let [ks (sec/generate-key)]
                      (sec/save-key! ks (.getPath key-file))
                      ks))
        kn (sec/key-name ["cork"] (:pub-bytes key-state))
        signer (sec/signer key-state kn)
        cert-data (cert/self-signed-cert {:key-state key-state
                                          :key-name kn
                                          :version "v1"})
        ;; NDN: the same router, adapted to Interests
        ndn-inner (adapter/ndn-handler {:router router
                                        :base ["cork"]
                                        :signer signer})
        ;; the certificate for the trust bootstrap: CanBePrefix <kn>/self
        ndn (fn [interest]
              (if (name/prefix-of? (name/append kn "self") (:name interest))
                cert-data
                (ndn-inner interest)))
        ;; HTTP: the plain Reitit ring handler
        http (ring/ring-handler router
                                (fn [_] {:status 404 :body "not found"}))]
    (println (str "corkboard server: KeyName " (name/uri kn)))
    (println (str "corkboard server: NDN udp4://127.0.0.1:" udp-port
                  " (route /cork), HTTP :" http-port))
    (flush)
    (future (jetty/run-jetty http {:port http-port :join? false}))
    (producer/serve! (udp/open udp-port) ndn)))
