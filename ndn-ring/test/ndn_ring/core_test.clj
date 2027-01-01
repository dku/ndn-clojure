(ns ndn-ring.core-test
  (:require [clojure.test :refer [deftest is testing]]
            [reitit.core :as r]
            [ndn-ring.core :as adapter]
            [icn-clj.name :as name]
            [icn-clj.packet :as pkt]
            [icn-clj.security :as sec]
            [icn-clj.tlv :as tlv]))

(def router
  (r/router
   [["/api/notes" {:get {:handler (constantly {:status 200 :body "list"})}
                   :post {:handler (fn [req] {:status 201 :body (str "created:" (tlv/utf8-str (:body req)))})}}]
    ["/api/notes/:id" {:get {:handler (fn [{:keys [path-params]}]
                                        {:status 200 :body (str "note " (:id path-params))})}}]]))

(deftest ring-side-dispatch
  ;; The same route table also serves plain HTTP via reitit.ring.
  (let [ring-router (r/router [["/api/notes" {:get {:handler (constantly {:status 200 :body "list"})}
                                              :post {:handler (fn [req] {:status 201 :body (str "created:" (tlv/utf8-str (:body req)))})}}]
                               ["/api/notes/:id" {:get {:handler (fn [{:keys [path-params]}]
                                                                   {:status 200 :body (str "note " (:id path-params))})}}]]
                              {:compile (fn [[_ data] _] data)})
        app ((requiring-resolve 'reitit.ring/ring-handler)
             ring-router
             (fn [_] {:status 404 :body "DEFAULT"}))]
    (is (= {:status 200 :body "note 42"}
           (app {:request-method :get :uri "/api/notes/42"})))
    (is (= {:status 200 :body "list"}
           (app {:request-method :get :uri "/api/notes"})))
    (is (= {:status 201 :body "created:milk"}
           (app {:request-method :post :uri "/api/notes" :body (tlv/utf8 "milk")})))
    (is (= {:status 404 :body "DEFAULT"}
           (app {:request-method :get :uri "/nope"})))))

(def base ["spike" "ring"])

(deftest route-matching
  (testing "exact path with params"
    (let [m (adapter/match-route router base (name/from-uri "/spike/ring/api/notes/42"))]
      (is (= "/api/notes/:id" (:template m)))
      (is (= {:id "42"} (:path-params m)))))
  (testing "full name matches :id route (version-ish components are ids here)"
    (let [m (adapter/match-route router base (name/from-uri "/spike/ring/api/notes/v123"))]
      (is (= "/api/notes/:id" (:template m)))
      (is (= {:id "v123"} (:path-params m)))))
  (testing "extra trailing component stripped as a version"
    (let [m (adapter/match-route router base (name/from-uri "/spike/ring/api/notes/42/v9"))]
      (is (= "/api/notes/:id" (:template m)))
      (is (= {:id "42"} (:path-params m)))))
  (testing "POST with a unique suffix name dispatches to the collection route"
    (let [m (adapter/match-route router base (name/from-uri "/spike/ring/api/notes/p1") :post)]
      (is (= "/api/notes" (:template m))))
    (let [m (adapter/match-route router base (name/from-uri "/spike/ring/api/notes/p1") :get)]
      (is (= "/api/notes/:id" (:template m)) "GET prefers the exact resource name")))
  (testing "no base prefix"
    (is (nil? (adapter/match-route router base (name/from-uri "/other/api/notes")))))
  (testing "no matching route"
    (is (nil? (adapter/match-route router base (name/from-uri "/spike/ring/nope"))))))

(deftest request-building
  (let [get-i (pkt/parse-interest (pkt/encode-interest {:name (name/from-uri "/spike/ring/api/notes/42")}))
        get-m (adapter/match-route router base (:name get-i))
        req (adapter/interest->request get-i get-m
                                       (adapter/path-components base (:name get-i)))]
    (is (= :get (:request-method req)))
    (is (= {:id "42"} (:path-params req)))
    (is (= "/api/notes/42" (:uri req)))
    (is (nil? (:body req))))
  (let [post-i (pkt/parse-interest (pkt/encode-interest {:name (name/from-uri "/spike/ring/api/notes")
                                                         :params (tlv/utf8 "buy milk")}))
        post-m (adapter/match-route router base (:name post-i))
        req (adapter/interest->request post-i post-m
                                       (adapter/path-components base (:name post-i)))]
    (is (= :post (:request-method req)))
    (is (= "buy milk" (tlv/utf8-str (:body req))))))

(deftest response-to-data
  (let [key (sec/generate-key)
        signer (sec/signer key ["spike" "ring" "KEY" "test"])
        data (adapter/response->data signer (name/from-uri "/spike/ring/api/notes")
                                     {:status 200 :body "hello" :freshness 1000})
        parsed (pkt/parse-data data)]
    (is (= "/spike/ring/api/notes" (name/uri (:name parsed))))
    (is (= "hello" (tlv/utf8-str (:content parsed))))
    (is (= 1000 (:freshness (:meta parsed))))
    (is (sec/ed25519-verify (:pub-bytes key) (:signed-portion parsed) (:sig-value parsed)))))

(deftest handler-dispatch
  (let [key (sec/generate-key)
        signer (sec/signer key ["spike" "ring" "KEY" "test"])
        handler (adapter/ndn-handler {:router router :base base :signer signer})]
    (testing "GET with path param"
      (let [interest {:name (name/from-uri "/spike/ring/api/notes/7")}
            data (handler interest)
            parsed (pkt/parse-data data)]
        (is (= "note 7" (tlv/utf8-str (:content parsed))))))
    (testing "POST with parameters"
      (let [interest {:name (name/from-uri "/spike/ring/api/notes")
                      :params (tlv/utf8 "milk")}
            data (handler interest)
            parsed (pkt/parse-data data)]
        (is (= "created:milk" (tlv/utf8-str (:content parsed))))))
    (testing "unmatched name returns nil"
      (is (nil? (handler {:name (name/from-uri "/spike/ring/nope")}))))))

(deftest name-generation
  (is (= 5 (count (adapter/name-for base "/api/notes/42"))))
  (is (= "/spike/ring/api/notes/42"
         (name/uri (adapter/name-for base "/api/notes/42")))))
