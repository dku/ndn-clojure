(ns ndn-reframe.effect
  "re-frame effect :ndn/fetch.

  Fetch named Data through NDNts (exposed as window.NDN by the esbuild
  runtime bundle, see js-runtime/ndn-runtime.mjs), optionally verified:
    :trust  pinned key NAME -> fetch and verify the self-signed certificate,
            then enforce the KeyLocator policy (NDN trust bootstrap)
    :key    pinned raw Ed25519 public key (hex) -> plain signature check
    neither -> unverified fetch

  Config keys:
    :name           NDN name URI (use ndn-reframe.naming/name-uri)
    :ws-url         forwarder WebSocket face (default ws://127.0.0.1:19696)
    :can-be-prefix? express a CanBePrefix Interest
    :retx           retransmissions (default 1)
    :on-success     event vector; dispatched with the result map
                    {:name uri, :content text, :ms 0.1ms ticks, :verified bool}
    :on-error       event vector; dispatched with {:message string}"
  (:require [re-frame.core :as rf]
            [clojure.string :as str]))

(def ^:private NDN (.-NDN js/globalThis))
(def ^:private consume (.-consume NDN))
(def ^:private WsTransport (.-WsTransport NDN))
(def ^:private Interest (.-Interest NDN))
(def ^:private Name (.-Name NDN))
(def ^:private LLVerify (.-LLVerify NDN))

(defonce face-promise (atom nil))

(defn ensure-face!
  "Connect to the forwarder's WebSocket face once per page."
  [ws-url]
  (or @face-promise
      (reset! face-promise (.createFace WsTransport #js {} ws-url))))

;; ---------------------------------------------------------------------------
;; helpers
;; ---------------------------------------------------------------------------

(defn- hex->bytes [hex]
  (let [hex (str/replace hex #"\s" "")
        n (/ (count hex) 2)
        out (js/Uint8Array. n)]
    (dotimes [i n]
      (aset out i (js/parseInt (subs hex (* 2 i) (+ 2 (* 2 i))) 16)))
    out))

(defn- text-of [data]
  (.decode (js/TextDecoder.) (.-content data)))

(defn- verify-with
  "Low-level Ed25519 check. Returns a promise that rejects on mismatch."
  [web-key input sig]
  (-> (js/crypto.subtle.verify #js {:name "Ed25519"} web-key sig input)
      (.then (fn [ok]
               (when-not ok
                 (throw (js/Error. "Ed25519 signature mismatch")))))))

(defn- ll-verify!
  "Run pkt[LLVerify.OP](fn) over the packet's signed portion. The method must
  be called with the packet as receiver (extracting it loses `this`)."
  [pkt verify-fn]
  (let [f (aget pkt (.-OP LLVerify))]
    (.call f pkt (fn [input sig] (verify-fn input sig)))))

(defn- dispatch-to [target payload]
  (when target
    (rf/dispatch (conj (if (vector? target) target [target]) payload))))

(defn- report-error [on-error err]
  (dispatch-to on-error {:message (.-message err)}))

(defn- build-interest
  "Build an NDNts Interest; optional CanBePrefix and MustBeFresh flags."
  [name can-be-prefix? must-be-fresh?]
  (let [interest (new Interest (new Name name))]
    (when can-be-prefix? (set! (.-canBePrefix interest) true))
    (when must-be-fresh? (set! (.-mustBeFresh interest) true))
    interest))

;; ---------------------------------------------------------------------------
;; verifiers
;; ---------------------------------------------------------------------------

(defn- raw-verifier
  "Verifier from a pinned raw 32-byte Ed25519 public key (hex)."
  [hex]
  (-> (js/crypto.subtle.importKey
       "raw" (hex->bytes hex) #js {:name "Ed25519"} false #js ["verify"])
      (.then (fn [web-key]
               (clj->js
                {:verify (fn [pkt]
                           (ll-verify! pkt (partial verify-with web-key)))})))))

(defn- policy-verifier
  "Verify with the web-key and enforce KeyLocator == the pinned key name."
  [web-key trust-name]
  (clj->js
   {:verify
    (fn [pkt]
      (let [kl (some-> pkt .-sigInfo .-keyLocator .-name)]
        (if (and kl (.equals (new Name trust-name) kl))
          (ll-verify! pkt (partial verify-with web-key))
          (js/Promise.reject
           (js/Error. (str "KeyLocator " kl " is not " trust-name))))))}))

(defn- check-cert!
  "Validate the certificate Data's name and ContentType; throw on mismatch."
  [trust-name cert-data]
  (let [cert-name (.-name cert-data)
        trust (new Name trust-name)]
    (when-not (.isPrefixOf trust cert-name)
      (throw (js/Error. (str "cert " cert-name " not under " trust-name))))
    (when-not (= (+ (.-length trust) 2) (.-length cert-name))
      (throw (js/Error. "cert name must be <key>/self/<version>")))
    (when-not (= "self" (.-text (.get cert-name (.-length trust))))
      (throw (js/Error. "cert name must contain /self")))
    (when-not (= 2 (.-contentType cert-data))
      (throw (js/Error. "cert ContentType is not KEY(2)")))
    cert-data))

(defn- cert-verifier
  "Fetch the self-signed certificate for the pinned key name, check it, verify
  its self-signature with the embedded key, and return the policy verifier."
  [trust-name]
  (let [cert-interest (new Interest
                          (new Name (str trust-name "/self"))
                          (.-CanBePrefix Interest))]
    (-> (consume cert-interest #js {:retx 2})
        (.then
         (fn [cert-data]
           (-> (js/crypto.subtle.importKey
                "spki" (.-content cert-data)
                #js {:name "Ed25519"} false #js ["verify"])
               (.then
                (fn [web-key]
                  (-> (ll-verify! (check-cert! trust-name cert-data)
                                  (partial verify-with web-key))
                      (.then (fn []
                               (policy-verifier web-key trust-name))))))))))))

;; ---------------------------------------------------------------------------
;; the effect
;; ---------------------------------------------------------------------------

(rf/reg-fx
 :ndn/fetch
 (fn [{:keys [name ws-url on-success on-error can-be-prefix? must-be-fresh? trust key retx]}]
   (let [ws-url (or ws-url "ws://127.0.0.1:19696")
         retx (or retx 1)]
     (-> (ensure-face! ws-url)
         (.then
          (fn [_]
            (cond
              trust (cert-verifier trust)
              key (raw-verifier key)
              :else (js/Promise.resolve nil))))
         (.then
          (fn [verifier]
            (let [t0 (.now js/performance)]
              (-> (consume (build-interest name can-be-prefix? must-be-fresh?)
                           #js {:retx retx :verifier verifier})
                  (.then
                   (fn [data]
                     (dispatch-to
                      on-success
                      {:name (str (.-name data))
                       :content (text-of data)
                       :ms (js/Math.round (* (- (.now js/performance) t0) 10))
                       :verified (boolean verifier)})))
                  (.catch (fn [err] (report-error on-error err)))))))
         (.catch (fn [err] (report-error on-error err)))))))

;; ---------------------------------------------------------------------------
;; segmented fetch
;; ---------------------------------------------------------------------------

(defn- concat-uint8
  "Concatenate Uint8Arrays in order."
  [arrays]
  (let [out (js/Uint8Array. (reduce + 0 (map #(.-length %) arrays)))]
    (loop [off 0
           [a & more] (seq arrays)]
      (when a
        (.set out a off)
        (recur (+ off (.-length a)) more)))
    out))

(defn- nni->number
  "Decode big-endian NNI bytes (as in a FinalBlockId name component)."
  [u8]
  (loop [i 0
         n 0]
    (if (>= i (.-length u8))
      n
      (recur (inc i) (+ (* n 256) (aget u8 i))))))

(defn- final-block-of
  "NDNts exposes FinalBlockId as a NameComponent; decode its NNI value."
  [data]
  (when-let [fbid (.-finalBlockId data)]
    (nni->number (.-value fbid))))

(defn- segment-fetch
  "Fetch one segment by exact name; resolve to {:segment n :content bytes
  :final-block-id n}."
  [prefix-uri n verifier retx]
  (-> (consume (build-interest (str prefix-uri "/" n) false false)
               #js {:retx retx :verifier verifier})
      (.then (fn [data] {:segment n
                         :content (.-content data)
                         :final-block-id (or (final-block-of data) 0)}))))

(rf/reg-fx
 :ndn/fetch-segmented
 (fn [{:keys [name ws-url on-success on-error trust key retx parallel]}]
   (try
     (let [ws-url (or ws-url "ws://127.0.0.1:19696")
         retx (or retx 1)
         parallel (or parallel 6)]
     (-> (ensure-face! ws-url)
         (.then
          (fn [_]
            (cond
              trust (cert-verifier trust)
              key (raw-verifier key)
              :else (js/Promise.resolve nil))))
         (.then
          (fn [verifier]
            (let [t0 (.now js/performance)]
              ;; /latest version pointer: exact Interest so the content store
              ;; can never answer with unrelated descendants like certs, and
              ;; MustBeFresh so a pointer cached from an earlier producer
              ;; instance cannot shadow a live one
              (-> (consume (build-interest (str name "/latest") false true)
                           #js {:retx retx :verifier verifier})
                  (.then
                   (fn [pointer]
                     (let [version (text-of pointer)
                           prefix-uri (str name "/" version)]
                       ;; segment 0 yields the FinalBlockId
                       (-> (segment-fetch prefix-uri 0 verifier retx)
                           (.then
                            (fn [seg0]
                              (let [content0 (:content seg0)
                                    final-id (:final-block-id seg0)]
                                (-> (js/Promise.all
                                     (map #(segment-fetch prefix-uri % verifier retx)
                                          (range 1 (inc final-id))))
                                    (.then
                                     (fn [rest-segs]
                                       (let [by-n (into {0 content0}
                                                        (map (juxt :segment :content) rest-segs))
                                             content (concat-uint8
                                                      (map #(get by-n %) (range (inc final-id))))]
                                         (dispatch-to
                                          on-success
                                          {:name prefix-uri
                                           :version version
                                           :content (.decode (js/TextDecoder.) content)
                                           :bytes (.-length content)
                                           :segments (inc final-id)
                                           :parallel parallel
                                           :ms (js/Math.round (* (- (.now js/performance) t0) 10))
                                           :verified (boolean verifier)}))))))))))))
                  (.catch (fn [err] (report-error on-error err)))))))
     (catch :default e
       (report-error on-error e)))))))

;; ---------------------------------------------------------------------------
;; write path: POST Interests
;; ---------------------------------------------------------------------------

(rf/reg-fx
 :ndn/post
 ;; A POST: an Interest carrying ApplicationParameters, awaiting one Data
 ;; answer (conventionally a small status object). Config keys:
 ;;   :name        unique suffixed NDN name (use a nonce: the content store
 ;;                must never answer a POST from cached GET data)
 ;;   :params      string payload (ApplicationParameters, UTF-8 encoded)
 ;;   :ws-url      forwarder WebSocket face (default ws://127.0.0.1:19696)
 ;;   :retx        retransmissions (default 1)
 ;;   :trust / :key  optional verification of the answer, as in :ndn/fetch
 ;;   :on-success  event vector; dispatched with {:name uri, :content text}
 ;;   :on-error    event vector; dispatched with {:message string}
 (fn [{:keys [name params ws-url on-success on-error trust key retx]}]
    (-> (ensure-face! (or ws-url "ws://127.0.0.1:19696"))
        (.then
         (fn [_]
           (cond
             trust (cert-verifier trust)
             key (raw-verifier key)
             :else (js/Promise.resolve nil))))
        (.then
         (fn [verifier]
           (let [interest (build-interest name false false)]
             (set! (.-appParameters interest)
                   (.encode (js/TextEncoder.) (str params)))
             ;; NDNts requires a ParamsSha256DigestComponent in the name for
             ;; Interests with AppParameters; updateParamsDigest computes the
             ;; digest over the AppParameters TLV and appends it.
             (-> (.updateParamsDigest interest)
                 (.then
                  (fn []
                    (-> (consume interest #js {:retx (or retx 1) :verifier verifier})
                        (.then (fn [data]
                                 (dispatch-to on-success
                                              {:name (str (.-name data))
                                               :content (text-of data)})))
                        (.catch (fn [err] (report-error on-error err))))))))))
        (.catch (fn [err] (report-error on-error err))))))
