(ns ndn-reframe.app
  "Demo re-frame app for the :ndn/fetch and :ndn/fetch-segmented effects:
  plain and trust-verified fetches of /spike/ring/api/notes (ndn-ring demo)
  and of the 720-byte segmented object /spike/seg (segmented-producer).

  Rendering: a minimal imperative view. re-frame owns the state and the
  effects; after every event (add-post-event-callback) the view rebuilds the
  DOM from the current db with plain createElement/addEventListener. No
  reagent/React integration: reagent's ratom-driven re-render proved
  unreliable under this React 18/shadow-cljs combination, and the effects
  are rendering-agnostic by design."
  (:require [re-frame.core :as rf]
            [ndn-reframe.effect]
            [ndn-reframe.naming :as naming]))

(def trust-key "/spike/ring/KEY/712ce07c")
(def seg-trust-key "/spike/seg/KEY/11154f51")   ; from the seg-key.edn producer key

;; ---------------------------------------------------------------------------
;; events and subscriptions (unchanged re-frame idiom)
;; ---------------------------------------------------------------------------

(rf/reg-event-db
 ::init
 (fn [_ _] {:status :idle :notes nil :err nil :meta nil
            :seg-status :idle :seg-err nil :seg-meta nil :seg-preview nil}))

(rf/reg-event-db
 ::notes-loaded
 (fn [db [_ result]]
   (assoc db :status :done
             :notes (:content result)
             :meta (dissoc result :content))))

(rf/reg-event-db
 ::notes-error
 (fn [db [_ err]]
   (assoc db :status :error :err (or (:message err) (str err)))))

(rf/reg-event-db
 ::seg-loaded
 (fn [db [_ result]]
   (assoc db :seg-status :done
             :seg-meta (dissoc result :content)
             :seg-preview (str "[" (:bytes result) " bytes] "
                               (subs (:content result) 0 (min 40 (count (:content result))))
                               " ..."))))

(rf/reg-event-db
 ::seg-error
 (fn [db [_ err]]
   (assoc db :seg-status :error :seg-err (or (:message err) (str err)))))

(rf/reg-event-fx
 ::fetch
 (fn [{db :db} [_ mode]]
   {:db (assoc db :status :loading :err nil :notes nil)
    :ndn/fetch {:name (naming/name-uri "/spike/ring" "/api/notes")
                :ws-url "ws://127.0.0.1:19696"
                :on-success [::notes-loaded]
                :on-error [::notes-error]
                :trust (when (= mode :trust) trust-key)}}))

(rf/reg-event-fx
 ::fetch-seg
 (fn [{db :db} [_ mode]]
   {:db (assoc db :seg-status :loading :seg-err nil :seg-meta nil :seg-preview nil)
    :ndn/fetch-segmented {:name "/spike/seg"
                          :ws-url "ws://127.0.0.1:19696"
                          :parallel 6
                          :on-success [::seg-loaded]
                          :on-error [::seg-error]
                          :trust (when (= mode :trust) seg-trust-key)}}))

(rf/reg-sub ::status (fn [db _] (:status db)))
(rf/reg-sub ::notes (fn [db _] (:notes db)))
(rf/reg-sub ::err (fn [db _] (:err db)))
(rf/reg-sub ::meta (fn [db _] (:meta db)))
(rf/reg-sub ::seg-status (fn [db _] (:seg-status db)))
(rf/reg-sub ::seg-err (fn [db _] (:seg-err db)))
(rf/reg-sub ::seg-meta (fn [db _] (:seg-meta db)))
(rf/reg-sub ::seg-preview (fn [db _] (:seg-preview db)))
(rf/reg-sub ::db-dump (fn [db _] db))

;; ---------------------------------------------------------------------------
;; imperative view
;; ---------------------------------------------------------------------------

(defn- el
  "Build a DOM element: (el \"div\" \"text\" {:style \"...\"} child-node ...)"
  [tag & children]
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
            (aset node (name k) v)))
        :else (.appendChild node child)))
    node))

(defn- button [label dispatch]
  (el "button" label {:on-click #(rf/dispatch dispatch)
                      :style "margin-right:8px"}))

(defn- h1 [text] (el "h1" text))
(defn- h2 [text] (el "h2" text))
(defn- div [text] (el "div" text))
(defn- pre [text]
  (el "pre" text {:style "margin-top:12px;white-space:pre-wrap;background:#151b23;padding:10px;border-radius:6px"}))
(defn- err-div [text]
  (el "div" text {:style "color:#f85149"}))

(defn render-now! []
  (let [app (.getElementById js/document "app")
        db @(rf/subscribe [::db-dump])
        status (:status db)
        meta (:meta db)
        err (:err db)
        notes (:notes db)
        seg-status (:seg-status db)
        seg-meta (:seg-meta db)
        seg-err (:seg-err db)
        seg-preview (:seg-preview db)]
    (.replaceChildren app)
    (.appendChild
     app
     (el "div" {:style "font-family:ui-monospace,monospace;padding:20px;color:#e6edf3"}
         (h1 "ndn-reframe")
         (div "re-frame :ndn/fetch - fetch /spike/ring/api/notes over NDN")
         (el "div" {:style "margin:12px 0"}
             (button "Fetch (unverified)" [::fetch :plain])
             (button "Fetch (trust)" [::fetch :trust]))
         (div (str "Status: " (pr-str status)))
         (when meta
           (div (str "name=" (:name meta) "  latency=" (:ms meta) "x0.1ms"
                     "  verified=" (pr-str (:verified meta)))))
         (when err (err-div (str "Error: " (pr-str err))))
         (when notes (pre (str notes)))
         (h2 "Segmented fetch")
         (div "re-frame :ndn/fetch-segmented - /spike/seg (720 bytes, 12 segments)")
         (el "div" {:style "margin:12px 0"}
             (button "Fetch segmented (unverified)" [::fetch-seg :plain])
             (button "Fetch segmented (trust)" [::fetch-seg :trust]))
         (div (str "Seg status: " (pr-str seg-status)))
         (when seg-meta
           (div (str "name=" (:name seg-meta) "  version=" (:version seg-meta)
                     "  segments=" (:segments seg-meta)
                     "  latency=" (:ms seg-meta) "x0.1ms"
                     "  verified=" (pr-str (:verified seg-meta)))))
         (when seg-err (err-div (str "Seg error: " (pr-str seg-err))))
         (when seg-preview (pre seg-preview))))))

(defonce post-event-hook
  (rf/add-post-event-callback
   ::post-render
   (fn [_ _] (render-now!))))

(defn init []
  (rf/dispatch-sync [::init])
  (render-now!)
  ;; debug/test hook: dispatch events from the console
  (aset js/window "__rf" re-frame.core))
