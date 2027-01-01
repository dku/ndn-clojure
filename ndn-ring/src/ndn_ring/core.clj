(ns ndn-ring.core
  "Reitit-to-NDN adapter.

  One Reitit route table serves two transports:

  - HTTP (the app shell): the plain Reitit ring handler.
  - NDN: Interests are matched to the same routes; the handler's Ring-style
    response map is converted into a signed NDN Data packet.

  Conventions:
  - A route path /api/notes/:id maps to the NDN name <base>/api/notes/<id>.
  - An Interest without ApplicationParameters is a GET; with
    ApplicationParameters it is a POST (the parameters bytes become :body).
  - An optional trailing name component (a version) is ignored for matching.
  - The handler receives a Ring-shaped request map and returns a Ring-style
    response; :body becomes the Data content and :freshness (ms) the
    FreshnessPeriod. HTTP status codes do not travel in Data; errors are
    conventionally body-only."
  (:require [reitit.core :as r]
            [icn-clj.name :as name]
            [icn-clj.packet :as pkt]
            [icn-clj.tlv :as tlv]))

(defn path-components
  "Strip the base prefix; returns the remaining components or nil."
  [base components]
  (when (name/prefix-of? base components)
    (vec (drop (count base) components))))

(defn match-route
  "Match an NDN name against the router, after stripping the base prefix and
  an optional trailing component. For GET, the full name is tried first (an
  exact resource name wins); for POST, the shorter route is tried first so a
  suffixed unique name still dispatches to the collection route."
  ([router base components] (match-route router base components :get))
  ([router base components method]
   (when-let [path (path-components base components)]
     (let [path (vec path)]
       (case method
         :post
         ;; POST names carry a unique suffix (and, when the Interest has
         ;; ApplicationParameters, a trailing ParamsSha256DigestComponent).
         ;; Try progressively LONGER prefixes starting from the topic level,
         ;; so the collection route wins over a suffixed resource route:
         ;; /topic -> /topic/post-<nounce> -> /topic/post-<nounce>/<digest>
         (some (fn [n]
                 (r/match-by-path router (name/uri (vec (take n path)))))
               (range 1 (inc (count path))))
         (or (when (seq path)
               (r/match-by-path router (name/uri path)))
             (when (> (count path) 1)
               (r/match-by-path router (name/uri (pop path))))
             ;; exact base prefix: the router's root route ("/")
             (when (empty? path)
               (r/match-by-path router "/"))))))))

(defn interest->request
  "Build a Ring-shaped request map from a parsed Interest and a Reitit match."
  [interest match path-components]
  {:request-method (if (some? (:params interest)) :post :get)
   :uri (name/uri path-components)
   :path-params (:path-params match)
   :params (:path-params match)
   :query-params {}
   :body (:params interest)
   :headers {}
   :ndn {:interest interest
         :match match
         :extra-components (vec (drop (count (name/from-uri (:path match))) path-components))}})

(defn response->data
  "Convert a Ring-style response map into an encoded Data packet.
  :body   string or bytes -> Content
  :freshness (ms)       -> MetaInfo FreshnessPeriod (default 60000)"
  ^bytes [signer rname response]
  (let [body (:body response)
        content (cond
                  (bytes? body) body
                  (nil? body) (byte-array 0)
                  (string? body) (tlv/utf8 body)
                  :else (tlv/utf8 (pr-str body)))]
    (pkt/build-data
     {:name rname
      :meta {:freshness (get response :freshness 60000)}
      :content content
      :signer signer})))

(defn ndn-handler
  "Build a icn-clj producer handler from a Reitit router.

    {:router router                 ; reitit router
     :base   [\"spike\" \"ring\"]      ; base name prefix (components)
     :signer (sec/signer ...)}       ; Data signer

  Returns (fn [interest-map] data-bytes-or-nil) suitable for
  icn-clj.producer. The Data name is the Interest name."
  [{:keys [router base signer]}]
  (fn [{:keys [name params] :as interest}]
    (let [method (if (some? params) :post :get)]
      (when-let [match (match-route router base name method)]
        (let [path (path-components base name)
              request (interest->request interest match path)
              method-data (get-in match [:data method])
              handler (if (fn? method-data) method-data (:handler method-data))]
          (when handler
            (when-let [response (handler request)]
              (when (map? response)
                (response->data signer name response)))))))))

(defn name-for
  "The NDN name for a route path under the base prefix.
  (name-for [\"spike\" \"ring\"] \"/api/notes/42\")
  => [\"spike\" \"ring\" \"api\" \"notes\" \"42\"]"
  [base path]
  (into (vec base) (name/from-uri path)))
