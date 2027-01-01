(ns ndn-ring.e2e-test
  "End-to-end: a consumer talks to the ndn-ring handler over a UDP loopback
  face, with signature verification, exactly like a forwarder-connected app."
  (:require [clojure.test :refer [deftest is testing]]
            [reitit.core :as r]
            [ndn-ring.core :as adapter]
            [icn-clj.face.udp :as udp]
            [icn-clj.consumer :as consumer]
            [icn-clj.producer :as producer]
            [icn-clj.packet :as pkt]
            [icn-clj.name :as name]
            [icn-clj.security :as sec]
            [icn-clj.tlv :as tlv])
  (:import [java.util.concurrent.atomic AtomicInteger]))

(def notes (atom {"1" "first note"}))
(def next-id (AtomicInteger. 2))

(def router
  (r/router
   [["/api/notes" {:get {:handler (fn [_] {:status 200 :body (pr-str @notes) :freshness 1000})}
                   :post {:handler (fn [{:keys [body]}]
                                     (let [id (str (.getAndIncrement next-id))
                                           text (if (bytes? body) (tlv/utf8-str body) (str body))]
                                       (swap! notes assoc id text)
                                       {:status 201 :body id :freshness 0}))}}]
    ["/api/notes/:id" {:get {:handler (fn [{:keys [path-params]}]
                                        (if-let [n (get @notes (:id path-params))]
                                          {:status 200 :body n :freshness 60000}
                                          {:status 404 :body "not found"}))}}]]))

(def base ["spike" "ring"])

(defn- serve-one! [psock handler]
  (future
    (let [{:keys [payload host port]} (udp/receive! psock)]
      (when-let [data (producer/handle-interest handler payload)]
        (udp/send! psock data host port)))))

(deftest get-and-post-over-udp
  (let [key (sec/generate-key)
        signer (sec/signer key (sec/key-name base (:pub-bytes key)))
        handler (adapter/ndn-handler {:router router :base base :signer signer})
        verifier (fn [parsed]
                   (sec/ed25519-verify (:pub-bytes key)
                                       (:signed-portion parsed)
                                       (:sig-value parsed)))]
    (testing "GET /api/notes/1"
      (let [psock (udp/open 0)
            csock (udp/open 0)
            server (serve-one! psock handler)
            interest (pkt/encode-interest {:name (name/from-uri "/spike/ring/api/notes/1")})]
        (try
          (let [{:keys [parsed]} (consumer/fetch! {:socket csock
                                                  :interest interest
                                                  :host "127.0.0.1"
                                                  :port (udp/port psock)
                                                  :retx 1
                                                  :timeout-ms 500
                                                  :verifier verifier})]
            (is (= "first note" (tlv/utf8-str (:content parsed))))
            (is (= 60000 (:freshness (:meta parsed)))))
          (finally
            (deref server 2000 nil)
            (udp/close! psock)
            (udp/close! csock)))))
    (testing "POST /api/notes"
      (let [psock (udp/open 0)
            csock (udp/open 0)
            server (serve-one! psock handler)
            interest (pkt/encode-interest {:name (name/from-uri "/spike/ring/api/notes")
                                           :params (tlv/utf8 "second note")})]
        (try
          (let [{:keys [parsed]} (consumer/fetch! {:socket csock
                                                  :interest interest
                                                  :host "127.0.0.1"
                                                  :port (udp/port psock)
                                                  :retx 1
                                                  :timeout-ms 500
                                                  :verifier verifier})]
            (is (= "2" (tlv/utf8-str (:content parsed))))
            (is (= "second note" (get @notes "2"))))
          (finally
            (deref server 2000 nil)
            (udp/close! psock)
            (udp/close! csock)))))
    (testing "GET /api/notes/99 -> 404 body"
      (let [psock (udp/open 0)
            csock (udp/open 0)
            server (serve-one! psock handler)
            interest (pkt/encode-interest {:name (name/from-uri "/spike/ring/api/notes/99")})]
        (try
          (let [{:keys [parsed]} (consumer/fetch! {:socket csock
                                                  :interest interest
                                                  :host "127.0.0.1"
                                                  :port (udp/port psock)
                                                  :retx 1
                                                  :timeout-ms 500
                                                  :verifier verifier})]
            (is (= "not found" (tlv/utf8-str (:content parsed)))))
          (finally
            (deref server 2000 nil)
            (udp/close! psock)
            (udp/close! csock)))))))
