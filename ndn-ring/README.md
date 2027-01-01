# ndn-ring

The Ring + Reitit adapter for NDN: one Reitit route table serves two
transports.

- HTTP (the app shell): the plain Reitit ring handler, as usual.
- NDN: Interests are matched to the same routes, the handler's Ring-style
  response map is converted into a signed Data packet.

## Conventions

| HTTP | NDN |
|---|---|
| `GET /api/notes/42` | Interest `/spike/ring/api/notes/42`, no ApplicationParameters |
| `POST /api/notes` (body) | Interest with `ApplicationParameters` = body bytes; use a unique name like `/spike/ring/api/notes/p1` so the content store cannot answer it (GET data under the same name would be served instead) |
| route path `/api/notes/:id` | name `<base>/api/notes/<id>`; one trailing extra component is treated as a version |
| `:body` of the response | Data Content |
| `:freshness` (ms) of the response | MetaInfo `FreshnessPeriod` |
| HTTP status codes | do not travel in Data; errors are body-only by convention |

For POST names with a suffix, the adapter tries the shorter route first; for
GET it tries the exact resource name first.

## Router setup

Route data uses the nested shape `{:get {:handler fn} :post {:handler fn}}`,
and the router is created with `:compile` that keeps the route data, because
`reitit.ring/ring-handler` resolves handlers as `(-> result method :handler)`:

```clojure
(def router
  (r/router
   [["/api/notes" {:get {:handler list-notes}
                   :post {:handler post-note}}]
    ["/api/notes/:id" {:get {:handler get-note}}]]
   {:compile (fn [[_ data] _] data)}))
```

`ndn-ring.core/ndn-handler` also accepts the flat shape `{:get handler}`.

## API

- `(ndn-handler {:router router :base ["spike" "ring"] :signer signer})`
  → a icn-clj producer handler: `(fn [interest] data-bytes-or-nil)`
- `(name-for base "/api/notes/42")` → the NDN name components
- `(match-route router base components [method])`
- `(interest->request interest match path-components)` → Ring request map
- `(response->data signer rname response)` → encoded Data

## Demo

```bash
cd ~/Documents/ndn-clojure/ndn-ring
./demo.sh       # starts the demo on udp4://127.0.0.1:17375 + Jetty on 18082,
                # registers /spike/ring in the spike NDNd
clojure -J-Djava.net.preferIPv4Stack=true -M -m check
```

The check drives the real forwarder path: consumer → NDNd (UDP 16363) →
`/spike/ring` route → demo producer, with a signed list, a POST via
ApplicationParameters, and a fresh read-back of the created note.

Browser: `http://localhost:18081/?name=/spike/ring/api/notes` (the spike
page; unverified fetch, since the demo's key is not pinned there).

HTTP: `http://127.0.0.1:18082/api/notes`.

## Tests

```bash
clojure -J-Djava.net.preferIPv4Stack=true -M:test
```

7 tests, 34 assertions: name-to-route matching (params, versions, POST
suffixes), Ring request building, response-to-Data conversion, ring-side
dispatch, and UDP end-to-end GET/POST/404 with signature verification.

## Notes and limitations

- Status codes do not travel; the demo's 404 is body-only.
- POST responses can be answered from the content store when the Interest
  name is already cached; unique suffixed names avoid this (see the check
  example).
- No payload encryption; the app shell and login stay HTTPS.
