(ns clj-ndn.segmented
  "Segmented object fetch: discover the version with a CanBePrefix Interest,
  then fetch all segments (FinalBlockId) and reassemble the content.

  Transport: UDP by default (:socket :host :port). For stream faces, pass
  :face (discovery connection) and :face-maker (fn [] new-face) so each
  parallel worker gets its own connection."
  (:require [clj-ndn.face.udp :as udp]
            [clj-ndn.face.stream :as stream]
            [clj-ndn.consumer :as consumer]
            [clj-ndn.packet :as pkt]
            [clj-ndn.name :as name]
            [clj-ndn.tlv :as tlv]))

(defn- segment-number
  "Parse the final component as a non-negative integer, else nil."
  [components]
  (when (seq components)
    (let [s (name/component-at components (dec (count components)))]
      (when (re-matches #"[0-9]+" s)
        (Long/parseLong s)))))

(defn discover!
  "CanBePrefix Interest for `name`. Returns {:data parsed, :prefix components
  (name without the segment component), :segment n, :final-block-id n}."
  [{:keys [name must-be-fresh? retx timeout-ms verifier] :as opts}]
  (let [interest (pkt/encode-interest {:name name
                                       :can-be-prefix? true
                                       :must-be-fresh? (boolean must-be-fresh?)})
        {:keys [parsed]} (consumer/fetch! (assoc opts
                                                 :interest interest
                                                 :retx retx
                                                 :timeout-ms timeout-ms
                                                 :verifier verifier))
        components (:name parsed)]
    {:data parsed
     :prefix (vec (pop components))
     :segment (or (segment-number components) 0)
     :final-block-id (or (:final-block-id (:meta parsed)) 0)}))

(defn- fetch-segment!
  "Fetch one segment by exact name over its own connection/socket."
  [{:keys [host port prefix segment verifier retx timeout-ms face-maker]}]
  (let [stream? (some? face-maker)
        face (if stream? (face-maker) (udp/open 0))]
    (try
      (let [interest (pkt/encode-interest
                      {:name (name/append prefix (str segment))})
            base {:interest interest :retx retx :timeout-ms timeout-ms
                  :verifier verifier}
            {:keys [parsed]} (consumer/fetch!
                              (if stream?
                                (assoc base :face face)
                                (assoc base :socket face :host host :port port)))]
        {:segment segment :data parsed})
      (finally
        (if stream? (stream/close! face) (udp/close! face))))))

(defn segmented-fetch!
  "Fetch every segment of the object named `name` and concatenate contents.

  opts: :name, :verifier, :retx (default 1), :timeout-ms (default 4000),
  :must-be-fresh? (discovery), :parallel (default 4), and either
    :socket :host :port  (UDP, one socket per worker) or
    :face + :face-maker  (stream; discovery on :face, one new connection per
                          worker via (face-maker))

  Returns {:prefix components, :version string-or-nil, :final-block-id n,
           :segments n, :content bytes (concatenated), :verified bool}."
  [{:keys [name verifier retx timeout-ms parallel must-be-fresh?]
    :or {retx 1 timeout-ms 4000}
    :as opts}]
  (let [{:keys [data prefix segment final-block-id]} (discover! opts)
        total (inc final-block-id)
        remaining (remove #(= % segment) (range total))
        window (max 1 (or parallel 4))
        fetched (atom {segment data})
        ;; round-robin partition of the remaining segment numbers, one
        ;; deterministic list per worker (no shared mutable queue)
        workers (doall
                 (for [w (range (min window (count remaining)))]
                   (future
                     (doseq [s (take-nth window (drop w remaining))]
                       (swap! fetched assoc s
                              (:data (fetch-segment!
                                      (assoc opts :prefix prefix :segment s))))))))]
    (run! deref workers)
    (when-not (every? #(contains? @fetched %) (range total))
      (throw (ex-info "missing segments" {:expected total
                                          :got (count @fetched)})))
    {:prefix prefix
     :version (when (> (count prefix) (count name))
                (name/component-at prefix (dec (count prefix))))
     :final-block-id final-block-id
     :segments total
     :content (apply tlv/cat-bytes
                     (map #(:content (get @fetched %)) (range total)))
     :verified (boolean verifier)}))
