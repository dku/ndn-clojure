(ns corkboard.model
  "The application logic shared by server and client.

  This is the heart of the representation story: one .cljc file, compiled
  twice. On the JVM it is loaded by corkboard.server; in the browser the
  very same namespace is compiled by ClojureScript into corkboard.client.

  What lives here, and why:
  - the note model and its validation rules: pure functions, no I/O, no
    platform calls, so the SAME code rejects a bad note in the client's
    compose form and on the server's write path;
  - the name scheme: the URI strings the client fetches and the route
    shapes the server matches (via ndn-ring) are produced by the same
    functions, so the two sides cannot drift apart;
  - the wire encoding of the data model (json-str): pure construction is
    shared; *parsing* stays platform-specific (data.json on the JVM,
    JSON.parse in the browser), because parsers need platform libraries;
  - display helpers (preview, elide): one formatting rule everywhere."
  (:require [clojure.string :as str]))

;; ---------------------------------------------------------------------------
;; constants
;; ---------------------------------------------------------------------------

(def base "/cork")

(def topics ["prog3" "seminar" "office-hours"])

;; ---------------------------------------------------------------------------
;; field rules (shared by the client form and the server write path)
;; ---------------------------------------------------------------------------

(defn valid-topic?
  [s]
  (and s (re-matches #"[a-z][a-z0-9-]{1,31}" s)))

(defn valid-author?
  [s]
  (and s (re-matches #"[A-Za-z][A-Za-z0-9. -]{0,31}" s)))

;; ---------------------------------------------------------------------------
;; the note model
;; ---------------------------------------------------------------------------

(defn validate-note
  "Pure validation of a submitted note. Returns
    {:ok note}       with the note trimmed and normalized, or
    {:errors {field message}}
  Identical results on the server and in the browser: it is the same code."
  [{:keys [topic author title body]}]
  (let [title (some-> title str/trim)
        body (some-> body str/trim)
        author (some-> author str/trim)
        errors (cond-> {}
                 (not (valid-topic? topic)) (assoc :topic "letters, digits, dashes (2-32 chars)")
                 (not (valid-author? author)) (assoc :author "a name is required")
                 (not (and title (<= 1 (count title) 80))) (assoc :title "1-80 characters")
                 (not (and body (<= 1 (count body) 1000))) (assoc :body "1-1000 characters"))]
    (if (seq errors)
      {:errors errors}
      {:ok {:topic topic :author author :title title :body body}})))

;; ---------------------------------------------------------------------------
;; the name scheme: where client fetches and server routes meet
;; ---------------------------------------------------------------------------

(defn topic-path
  "NDN name for a topic's note list: /cork/prog3"
  [topic]
  (str base "/" topic))

(defn note-path
  "NDN name for a single note: /cork/prog3/42"
  [topic id]
  (str (topic-path topic) "/" id))

(defn post-path
  "NDN name for a write: a unique suffixed name under the topic, so the
  forwarder's content store can never answer a POST from cached GET data."
  [topic suffix]
  (str (topic-path topic) "/post-" suffix))

;; ---------------------------------------------------------------------------
;; portable JSON encoding (the wire format of the corkboard data model)
;; ---------------------------------------------------------------------------

(defn- json-esc
  [s]
  (-> s
      (str/replace "\\" "\\\\")
      (str/replace "\"" "\\\"")
      (str/replace "\n" "\\n")
      (str/replace "\r" "\\r")
      (str/replace "\t" "\\t")))

(defn json-str
  "Encode strings, numbers, keywords, nil, vectors and maps as JSON.
  Runs identically on the JVM and in the browser: the server uses this
  exact function for every Data content it produces."
  [x]
  (cond
    (string? x) (str "\"" (json-esc x) "\"")
    (number? x) (str x)
    (keyword? x) (json-str (name x))
    (true? x) "true"
    (false? x) "false"
    (nil? x) "null"
    (vector? x) (str "[" (str/join "," (map json-str x)) "]")
    (map? x) (str "{" (str/join ","
                                 (map (fn [[k v]]
                                        (str (json-str (name k)) ":" (json-str v)))
                                      x))
                  "}")
    :else (json-str (str x))))

;; ---------------------------------------------------------------------------
;; display logic (used by the client view; could equally drive server logs)
;; ---------------------------------------------------------------------------

(defn elide
  "Cut a string to at most n characters with an ellipsis marker."
  [s n]
  (if (<= (count s) n)
    s
    (str (subs s 0 (max 0 (- n 3))) "...")))

(defn preview-note
  "One-line summary of a note."
  [note]
  (str (elide (:title note) 60) "  (" (:author note) ", " (:ts note) ")"))

(defn now-ts
  "Current time as a display string. This is the one place that needs
  platform code: reader conditionals compile each branch only for its
  target, so the shared file stays shared."
  []
  #?(:clj  (.format (java.time.LocalDateTime/now)
                    (java.time.format.DateTimeFormatter/ofPattern "yyyy-MM-dd HH:mm"))
     :cljs (-> (.toISOString (js/Date.))
               (str/replace "T" " ")
               (subs 0 16))))
