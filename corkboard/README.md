# Corkboard: one application, three representations

Corkboard is a complete notice-board application over NDN, built to answer
one question: **where does application logic live when a Clojure app spans
a JVM server and a browser client, and how does it end up as code on each
side?**

The answer has three parts, one per file extension:

```text
corkboard.model.cljc   shared: the domain logic, written ONCE, compiled twice
corkboard.server.clj   server: storage, routes, signing, serving (JVM)
corkboard.client.cljs  client: interaction state and DOM (JavaScript)
```

```text
                 corkboard.model.cljc
                (domain logic: model,
                 validation, names, JSON,
                 display helpers)
                      │  one file, two targets
        ┌─────────────┴──────────────┐
        ▼                            ▼
  JVM (server)                JavaScript (browser)
  corkboard.server.clj        corkboard.client.cljs
  · storage, routes           · re-frame db + events
  · ndn-ring adapter          · ndn-reframe effects
  · icn-clj producer          · NDNts consume/express
  · Jetty (HTTP mirror)       · DOM (imperative view)
        │                            │
        └──────────┬─────────────────┘
                   ▼
             NDN Interest/Data (and HTTP mirror)
```

## The three representations

### 1. Shared logic: `corkboard.model.cljc`

Everything that must be identical on both ends lives in one `.cljc` file.
The compiler produces bytecode from it on the JVM and JavaScript in the
browser; the semantics are the same because it is the same source.

What belongs here, and why:

| Kind of logic | Example in corkboard | Why it is shared |
|---|---|---|
| the model | the note map | one definition of the data, not two |
| rules | `validate-note` (topic/author/title/body rules) | the client form and the server write path reject exactly the same inputs |
| names | `topic-path`, `note-path`, `post-path` | the client fetches and the server matches (via ndn-ring) the same name shapes |
| wire encoding | `json-str` | every Data content and every POST body is encoded by the same function |
| display | `elide`, `preview-note` | one formatting rule for summaries |

The one platform-specific piece (`now-ts`) uses reader conditionals, which
compile each branch only for its target:

```clojure
(defn now-ts []
  #?(:clj  (.format (java.time.LocalDateTime/now) ...)
     :cljs (-> (.toISOString (js/Date.)) ...)))
```

The write path shows the payoff: the client validates the form with
`corkboard.model/validate-note` before anything leaves the browser, and the
server runs the *same function* on the received bytes before touching its
store:

```clojure
;; corkboard.server/post-handler
(let [result (model/validate-note parsed)]     ; THE SHARED VALIDATOR
  (if-let [errors (:errors result)]
    {:body (model/json-str {"ok" false "errors" errors})}
    ...))
```

### 2. Server logic: `corkboard.server.clj`

This file contains what only the server can do: the store, the route
table, the signing key, and the serving loops. The route table is compiled
once and served twice: ndn-ring turns it into an icn-clj producer handler
for NDN and a plain Ring handler for the HTTP mirror, so HTTP and NDN see
exactly the same application.

```clojure
(def routes
  [["/"        {:get {:handler index-handler}}]
   ["/:topic"  {:get {:handler topic-handler}
                :post {:handler post-handler}}]])
```

NDN semantics map onto the routes by convention: an Interest without
ApplicationParameters is a GET, with them it is a POST; a POST Interest
carries a unique suffixed name so the forwarder's content store can never
answer it from cached GET data. Every answer is signed Data; the server's
self-signed certificate is served under `<key>/self` for the client's
trust bootstrap.

### 3. Client logic: `corkboard.client.cljs`

This file contains interaction state and effects: the re-frame db, the
events, and the DOM. There are no domain rules here. Reads dispatch
`:ndn/fetch`, writes dispatch `:ndn/post`, both with the pinned server key
name for verification:

```clojure
(rf/reg-event-fx ::load-index
  (fn [{db :db} _]
    {:db (assoc db :status :loading)
     :ndn/fetch {:name model/base              ; shared name scheme
                 :must-be-fresh? true          ; never a cached index
                 :trust (trust-key)            ; pinned server key
                 :on-success [::index-loaded]
                 :on-error [::ndn-error]}}))

(rf/reg-event-fx ::submit
  (fn [{db :db} _]
    (let [result (model/validate-note (:form db))]   ; shared validator
      (if-let [errors (:errors result)]
        {:db (assoc db :errors errors)}
        {:ndn/post {:name (model/post-path topic (str (random-uuid)))
                    :params (model/json-str (:ok result))
                    :on-success [::posted]
                    :on-error [::ndn-error]}}))))
```

## Running it

```bash
# server: NDN face on UDP 17380 (route /cork), HTTP mirror on 18083
cd ~/Documents/ndn-clojure/corkboard
clojure -J-Djava.net.preferIPv4Stack=true -M:cork-server 17380
# prints: corkboard server: KeyName /cork/KEY/<id>

# forwarder route (spike NDNd)
NDN_CLIENT_TRANSPORT=unix://$HOME/Documents/ndn-clojure/spike/ndnd.sock \
  $HOME/Documents/ndn-ice/bin/ndnd fw route-add \
  prefix=/cork face=udp4://127.0.0.1:17380 origin=255

# client build (npm install once)
npm install && npm run build
# then serve: copy public/ to spike/public/corkboard/ and open
# http://localhost:18081/corkboard/ (optionally ?trust=/cork/KEY/<id>)

# HTTP mirror check
curl http://127.0.0.1:18083/prog3
curl -X POST -d '{"topic":"prog3","author":"dku","title":"hi","body":"over http"}' \
     http://127.0.0.1:18083/prog3
```

The key name is stable across server restarts (the key is persisted in
`cork-key.edn`), so the pinned trust configuration stays valid.

## What to read in what order

1. `src/corkboard/model.cljc` — the shared logic
2. `src/corkboard/server.clj` — how it is served
3. `src/corkboard/client.cljs` — how it is consumed
4. `ndn-reframe/src/ndn_reframe/effect.cljs` — `:ndn/post` (the write path)
5. `ndn-ring/src/ndn_ring/core.clj` — the route-table adapter (now matches
   the root route, so the index at `/cork` works)
