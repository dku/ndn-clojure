(ns corkboard.client
  "The client side of Corkboard: re-frame events, subscriptions and a
  minimal imperative view.

  What ends up here: interaction state (the re-frame db), the events that
  change it, and the DOM. All I/O goes through the ndn-reframe effects
  (:ndn/fetch for reads, :ndn/post for writes) over NDNts. The validation,
  the name scheme and the wire encoding come from the SHARED
  corkboard.model namespace: this file contains no domain rules."
  (:require [re-frame.core :as rf]
            [corkboard.model :as model]
            [ndn-reframe.effect]))

;; The pinned key NAME of the corkboard server (trust bootstrap). Can be
;; overridden with ?trust=/cork/KEY/<id> in the URL.
(def default-trust-key "/cork/KEY/31816f75")

(defn trust-key []
  (let [m (js/URLSearchParams. (.-search js/location))]
    (or (.get m "trust") default-trust-key)))

;; ---------------------------------------------------------------------------
;; events
;; ---------------------------------------------------------------------------

(rf/reg-event-db
 ::init
 (fn [_ _]
   {:status :loading :err nil
    :topics nil :topic nil :notes nil :index-ms nil :verified nil
    :form {:topic (first model/topics) :author "" :title "" :body ""}
    :errors nil :posted nil}))

(rf/reg-event-db ::index-loaded
  (fn [db [_ result]]
    (let [data (js->clj (js/JSON.parse (:content result)) :keywordize-keys true)]
      (assoc db :status :done :topics (:topics data)
             :index-ms (:ms result) :verified (:verified result)))))

(rf/reg-event-db ::topic-loaded
  (fn [db [_ result]]
    (let [data (js->clj (js/JSON.parse (:content result)) :keywordize-keys true)]
      (assoc db :notes (:notes data) :status :done :err nil))))

(rf/reg-event-db ::select-topic
  (fn [db [_ topic]]
    (assoc db :topic topic :notes nil :status :loading :err nil :posted nil)))

(rf/reg-event-db ::field
  (fn [db [_ field value]]
    (assoc-in db [:form field] value)))

(rf/reg-event-db ::validation
  (fn [db [_ errors]]
    (assoc db :errors errors)))

(rf/reg-event-fx ::posted
  (fn [{db :db} [_ result]]
    (let [data (js->clj (js/JSON.parse (:content result)) :keywordize-keys true)
          topic (:topic (:form db))]
      {:db (assoc db :posted (:id data)
                  :errors nil
                  :form (update (:form db) assoc :title "" :body ""))
       ;; refresh the topic so the new note appears, verified as always
       :ndn/fetch {:name (model/topic-path topic)
                   :must-be-fresh? true
                   :trust (trust-key)
                   :on-success [::topic-loaded]
                   :on-error [::ndn-error]}})))

(rf/reg-event-db ::ndn-error
  (fn [db [_ err]]
    (assoc db :status :error :err (:message err))))

;; effect-driven events: reads and the write

(rf/reg-event-fx ::load-index
  (fn [{db :db} _]
    {:db (assoc db :status :loading :err nil)
     :ndn/fetch {:name model/base
                 :must-be-fresh? true        ; never serve a cached index
                 :trust (trust-key)
                 :on-success [::index-loaded]
                 :on-error [::ndn-error]}}))

(rf/reg-event-fx ::load-topic
  (fn [{db :db} [_ topic]]
    {:db (assoc db :topic topic :notes nil :status :loading :err nil)
     :ndn/fetch {:name (model/topic-path topic)
                 :must-be-fresh? true
                 :trust (trust-key)
                 :on-success [::topic-loaded]
                 :on-error [::ndn-error]}}))

(rf/reg-event-fx ::submit
  (fn [{db :db} _]
    (let [result (model/validate-note (:form db))]   ; THE SHARED VALIDATOR
      (if-let [errors (:errors result)]
        {:db (assoc db :errors errors)}
        {:db (assoc db :status :posting :errors nil)
         :ndn/post {:name (model/post-path (:topic (:form db))
                                           (str (random-uuid)))
                    :params (model/json-str (:ok result))   ; shared encoding
                    :trust (trust-key)                      ; verify the answer
                    :on-success [::posted]
                    :on-error [::ndn-error]}}))))

;; ---------------------------------------------------------------------------
;; subscriptions
;; ---------------------------------------------------------------------------

(rf/reg-sub ::db (fn [db _] db))

;; ---------------------------------------------------------------------------
;; minimal imperative view (see ndn-reframe for why not reagent here)
;; ---------------------------------------------------------------------------

(defn- el [tag & children]
  (let [node (.createElement js/document tag)]
    (doseq [child children]
      (cond
        (nil? child) nil
        (string? child) (.appendChild node (.createTextNode js/document child))
        (map? child)
        (doseq [[k v] child]
          (case k
            :style (set! (.-cssText (.-style node)) v)
            :on-click (.addEventListener node "click" v)
            :on-input (.addEventListener node "input" v)
            :value (set! (.-value node) v)
            (aset node (name k) v)))
        :else (.appendChild node child)))
    node))

(defn- button [label style on-click]
  (el "button" label {:on-click on-click :style style}))

(defn- input [value on-input placeholder style]
  (el "input" {:value (or value "") :on-input on-input
               :placeholder placeholder :style style}))

(defn- textarea [value on-input placeholder style]
  (let [ta (el "textarea" placeholder {:on-input on-input :style style})]
    (set! (.-value ta) (or value ""))
    ta))

(defn- err [s] (el "div" s {:style "color:#f85149;font-size:12px;margin-top:2px"}))

(defn- h1 [t] (el "h1" t))
(defn- h2 [t] (el "h2" t))
(defn- div [t] (el "div" t))
(defn- p [t] (el "p" t))
(defn- b [t] (el "b" t))
(defn- pre [t] (el "pre" t {:style "white-space:pre-wrap;background:#151b23;padding:10px;border-radius:6px;margin:8px 0"}))

(defn render! []
  (let [app (.getElementById js/document "app")
        db @(rf/subscribe [::db])
        {:keys [status err topics topic notes form errors posted index-ms verified]} db]
    (.replaceChildren app)
    (.appendChild
     app
     (el "div" {:style "font-family:ui-monospace,Menlo,monospace;color:#e6edf3;padding:20px;max-width:760px"}
         (h1 "Corkboard")
         (el "p" "Notice board over NDN: reads are Interests, verified against "
             (b (str "pinned key " (trust-key)))
             "; writes are POST Interests. Domain rules run from the same "
             "corkboard.model namespace on both ends.")
         (h2 "Topics")
         (let [row (el "div" {:style "margin:8px 0"})]
           (doseq [t topics]
             (when t
               (.appendChild row
                             (button (str (:topic t) " (" (:count t) ")"
                                          (when (= (:topic t) topic) " *"))
                                     "margin-right:8px"
                                     #(rf/dispatch [::load-topic (:topic t)])))))
           row)
         (when index-ms
           (div (str "index: " index-ms "x0.1ms, verified=" verified)))
         (h2 "Notes")
         (when (= status :loading) (div "loading ..."))
         (when err (div (str "error: " (pr-str err)) {:style "color:#f85149"}))
         (when notes
           (let [box (el "div" {})]
             (doseq [n (sort-by :id notes)]
               (.appendChild
                box
                (el "div" {:style "border-left:3px solid #30363d;padding:6px 10px;margin:8px 0;background:#10151c;border-radius:4px"}
                    (b (str (:title n) "  "))
                    (el "span" (str "(" (:author n) ", " (:ts n) ")")
                         {:style "color:#8a90a0"})
                    (div (model/elide (:body n) 200)))))
             box))
         (when posted (div (str "posted #" posted " (refreshing topic ...)")
                           {:style "color:#3fb950"}))
         (h2 "Compose")
         (el "div" {:style "margin:8px 0"}
             (let [sel (el "select" {:value (:topic form)
                                     :on-input #(rf/dispatch [::field :topic (-> % .-target .-value)])})]
               (doseq [t model/topics]
                 (let [o (el "option" t)]
                   (set! (.-value o) t)
                   (.appendChild sel o)))
               sel))
         (el "div" {:style "margin:6px 0"}
             (input (:author form) #(rf/dispatch [::field :author (-> % .-target .-value)])
                    "author" "width:99%;background:#10151c;color:#e6edf3;border:1px solid #30363d;border-radius:4px;padding:6px")
             (when-let [e (get errors "author")] (err e)))
         (el "div" {:style "margin:6px 0"}
             (input (:title form) #(rf/dispatch [::field :title (-> % .-target .-value)])
                    "title" "width:99%;background:#10151c;color:#e6edf3;border:1px solid #30363d;border-radius:4px;padding:6px")
             (when-let [e (get errors "title")] (err e)))
         (el "div" {:style "margin:6px 0"}
             (textarea (:body form) #(rf/dispatch [::field :body (-> % .-target .-value)])
                       "body" "width:99%;background:#10151c;color:#e6edf3;border:1px solid #30363d;border-radius:4px;padding:6px;height:64px")
             (when-let [e (get errors "body")] (err e)))
         (el "div" {:style "margin:10px 0"}
             (button "Post note" "" #(rf/dispatch [::submit])))
         (when errors
           (div (str "validation (corkboard.model, same rules as the server): "
                     (pr-str errors))
                {:style "color:#f2a65a"}))))))

(defonce post-event-hook
  (rf/add-post-event-callback ::render (fn [_ _] (render!))))

(defn init []
  (aset js/window "__rf" rf)
  (rf/dispatch-sync [::init])
  (render!)
  (rf/dispatch [::load-index]))
