# The NDN Clojure Stack

A platform and web stack for building Information-Centric Networking (ICN)
applications in Clojure and ClojureScript, built around the interactive
development style of Clojure and verified against a real NDN forwarder
(NDNd 1.5.3) and the NDNts browser library.

Work directory: `~/Documents/ndn-clojure/`. Everything here runs on a
single machine; no external infrastructure is needed.

## The components

| Component | Location | What it is |
|---|---|---|
| **icn-clj** | `icn-clj/`, [github.com/dku/icn-clj](https://github.com/dku/icn-clj) | The platform: an NDN protocol implementation in Clojure (TLV, names, packets, security, certificates, trust, segmentation, transports) |
| **spike** | `spike/` | A browser demo: NDNts in the browser talks to NDNd over WebSocket, NDNd talks to a Clojure producer over UDP |
| **ndn-ring** | `ndn-ring/` | A Ring/Reitit adapter: one route table served over HTTP (Jetty) and NDN at the same time |
| **ndn-reframe** | `ndn-reframe/` | re-frame effects for ClojureScript: `:ndn/fetch` and `:ndn/fetch-segmented`, with certificate-chain trust verification |

```text
  Chromium (NDNts)                 Clojure/ClojureScript
 ┌─────────────────────┐          ┌──────────────────────────────┐
 │  ndn-reframe app    │          │  icn-clj producers           │
 │  re-frame effects   │  WS      │  · ndn-ring  (routes)        │
 │  (consume, verify)  │══════════│  · segmented (objects)       │
 └─────────┬───────────┘          │  · chain     (certs + data)  │
           │ ws://127.0.0.1:19696 │  · spike     (hello world)   │
      ┌────▼──────────────────┐   └───────────▲──────────────────┘
      │  NDNd 1.5.3           │   UDP faces   │  UDP 17373/17377/17378/17379
      │  forwarder + CS       │◄──────────────┘
      │  (UDP/TCP 16363)      │
      └───────────────────────┘
```

The browser never talks HTTP to any application. Every fetch is an NDN
Interest/Data exchange through the forwarder, and trust is enforced in the
client, not by the transport.

---

## 1. icn-clj: the platform

icn-clj is a pure-Clojure implementation of the NDN wire format (NDN packet
specification v0.3) with a functional core and explicit I/O. Namespaces:

| Namespace | Contents |
|---|---|
| `icn-clj.tlv` | Type-Length-Value codec: 253-style VarNumbers, NNIs, `read-tlv`, `walk` |
| `icn-clj.name` | Names and name components (`from-uri`, `prefix-of?`, `component-at`) |
| `icn-clj.packet` | Interest and Data codecs, MetaInfo (FreshnessPeriod, FinalBlockId, ValidityPeriod), signature parsing |
| `icn-clj.security` | Ed25519 key generation, load/save, signers, `ed25519-verify` |
| `icn-clj.cert` | Certificate naming and construction: self-signed and issuer-signed |
| `icn-clj.trust` | Trust policies: chain walking, validity, anchors |
| `icn-clj.segmented` | Segmented objects: version discovery, parallel fetch, reassembly |
| `icn-clj.producer` / `icn-clj.consumer` | Serving loops and fetch with retransmission |
| `icn-clj.lp` | NDNLPv2 (fragmentation wrapper used by UDP faces) |
| `icn-clj.face.udp` / `icn-clj.face.stream` | UDP and Unix/TCP stream faces |

Packets are plain Clojure maps; wire encoding is pure functions. The design
goal is that every layer round-trips at the REPL, and a running service can
be redefined live.

### Example: encode and parse an Interest

```clojure
(require '[icn-clj.packet :as pkt]
         '[icn-clj.name :as name]
         '[icn-clj.tlv :as tlv])

(def interest (pkt/encode-interest
               {:name (name/from-uri "/hello/REPL") :can-be-prefix? true}))

(tlv/bytes->hex interest)
;; => "051b070d080568656c6c6f08045245504c21000a04dbedbee50c020fa0"

(pkt/parse-interest interest)
;; => {:name ["hello" "REPL"], :can-be-prefix? true, :lifetime 4000, ...}
```

### Example: a live producer, redefined from the REPL

`producer/serve-with-handler!` reads its handler from an atom on every
request, so `(reset! handler ...)` changes the behavior of a running
service without restarting it:

```clojure
(def key-state (sec/generate-key))
(def handler (atom nil))
(def psock (udp/open 17378))
(def server (future (producer/serve-with-handler! psock handler)))

(reset! handler
  (fn [{:keys [name]}]
    (when (name/prefix-of? (name/from-uri "/hello") name)
      (let [kn (sec/key-name ["hello"] (:pub-bytes key-state))]
        (pkt/build-data {:name name
                         :content (str "Hello, " (name/component-at name 1) "!")
                         :signer (sec/signer key-state kn)})))))

;; consume it
(consumer/fetch! {:socket (udp/open 0) :host "127.0.0.1" :port 17378
                  :interest (pkt/encode-interest {:name (name/from-uri "/hello/REPL")})
                  :retx 1 :timeout-ms 500})
;; content: "Hello, REPL!"

;; change the running service: one reset!, no restart
(reset! handler (fn [{:keys [name]}] ... "redefined live, no restart" ...))
```

The session below was recorded against the real library:

![REPL session](docs/images/repl-session.png)

The raw transcript is `icn-clj/docs/repl-session.txt`, and a line-by-line
tour is `icn-clj/docs/REPL.md`.

---

## 2. The forwarder and the browser spike

The spike proves the minimal path: a Clojure producer (`spike/producer/`)
signs Data under `/spike/clj`, NDNd routes it over a UDP face, and a
Chromium page consumes it over NDNd's WebSocket transport with NDNts. The
page verifies signatures in the browser and supports two trust modes:
pinning the raw Ed25519 key (`?key=<64-hex>`) or pinning the key name and
validating the certificate chain (`?trust=/spike/clj/KEY/<key-id>`).

![Browser spike with certificate trust](docs/images/spike-browser.png)

The log on the page shows the trust bootstrap in action: the Interest for
the self-signed certificate, the certificate answer, the self-signature
check, and the KeyLocator policy that every Data answer must then satisfy.

Measured through the forwarder: 3 ms on a cold cache, 0.5 ms on a hit
(`spike/MEASUREMENTS.md` has the full set).

---

## 3. Segmented objects

`icn-clj.segmented` fetches objects split into segments. Discovery avoids
the two classic content-store traps:

1. A CanBePrefix Interest for `/prefix` can be answered from the forwarder's
   content store with *any* cached descendant, including certificates.
2. A cached pointer to a dead version breaks every subsequent fetch.

So the producer serves an exact Interest for `/prefix/latest` whose Data
content is the version string; segment 0 then carries the FinalBlockId,
and the remaining segments are fetched in parallel with in-order
reassembly. Both the `/latest` Interest and application Interests set
MustBeFresh, so the content store can never hand out data cached from an
earlier producer instance (whose KeyLocator or version would be stale).

```clojure
;; icn-clj.segmented: segmented-fetch!
(let [result (segmented/segmented-fetch!
              {:name (name/from-uri "/spike/seg")
               :socket socket :host "127.0.0.1" :port 16363
               :parallel 6
               :verifier verifier})]
  {:bytes (:bytes result)          ; 720
   :segments (:segments result)    ; 12
   :content (:content result)})    ; reassembled in order
```

End to end through NDNd: 720 bytes in 12 segments of 60 bytes, fetched in
~13 ms (`-M:seg-producer` serves, `-M:seg-check` verifies).

---

## 4. Certificate chains and trust

`icn-clj.cert` builds certificates (self-signed roots, issuer-signed
intermediates, ValidityPeriod in the MetaInfo), and `icn-clj.trust`
provides `chain-verifier`: it walks the KeyLocator chain from the Data's
signer up to a self-signed root, checks name shapes, ContentType, validity
periods, and pairwise signatures, and accepts only when the root key name
is a pinned anchor.

```clojure
(def root-cert (cert/self-signed-cert {:key-state root-ks
                                       :key-name root-kn
                                       :version "v1" :validity validity}))
(def site-cert (cert/issue-cert {:subject-state site-ks
                                 :subject-key-name site-kn
                                 :issuer-state root-ks
                                 :issuer-cert-name root-cn
                                 :issuer-id "NA" :version "v1"
                                 :validity validity}))
;; app Data signed by the leaf key, KeyLocator = leaf certificate name
(def app-data (pkt/build-data {:name (name/from-uri "/site/app/data/1")
                               :content "hello over a certificate chain"
                               :signer (sec/signer leaf-ks leaf-cn)}))

(def verifier (trust/chain-verifier
               {:anchors #{"<root KEY name>"}
                :fetch {:socket s :host "127.0.0.1" :port cert-port}}))

(consumer/fetch! {:interest (pkt/encode-interest
                             {:name (name/from-uri "/site/app/data/1")
                              :must-be-fresh? true})
                  :verifier verifier ...})
```

Verified end to end: app Data through the forwarder plus a three-certificate
chain in ~30 ms; a wrong anchor is rejected. Note: NDNd v1.5.3 drops Data
whose MetaInfo contains a ValidityPeriod (unrecognized critical TLV 253),
so certificates currently travel directly from the producer while the app
Data still goes through the forwarder.

---

## 5. ndn-ring: one route table, two networks

ndn-ring adapts Ring/Reitit routing to NDN: a single route table serves
HTTP requests (Jetty) and NDN Interests (a Clojure producer) at the same
time, with POST Interests using unique suffixed names so the content store
cannot answer them from cached GET data.

```clojure
(def routes
  [["/api/notes"
    {:get  {:handler (fn [_] {:status 200 :body notes})}
     :post {:handler (fn [{:keys [params]}] (add-note! params))}}]])

;; same router for both worlds
(def http (ring/ring-handler router not-found))
(def ndn  (adapter/ndn-handler {:router router :base base :signer signer}))
```

Demo: `RING_PORT=17378 ./demo.sh` (NDN on UDP, HTTP on 18082). The route
`/spike/ring/api/notes` is then fetchable from the browser over NDN and
from `http://127.0.0.1:18082/api/notes` over HTTP.

---

## 6. ndn-reframe: re-frame effects

For ClojureScript applications, ndn-reframe registers two effects that
return results as re-frame events:

```clojure
;; plain or trust-verified fetch of named Data
:ndn/fetch {:name "/spike/ring/api/notes"
            :ws-url "ws://127.0.0.1:19696"
            :on-success [::notes-loaded]
            :on-error [::notes-error]
            :trust "/spike/ring/KEY/712ce07c"}   ; pinned key NAME

;; whole segmented object: /latest pointer, segment 0, parallel fetch
:ndn/fetch-segmented {:name "/spike/seg"
                      :parallel 6
                      :on-success [::seg-loaded]
                      :on-error [::seg-error]
                      :trust "/spike/seg/KEY/11154f51"}
```

`::notes-loaded` / `::seg-loaded` receive result maps:

```clojure
{:name "/spike/ring/api/notes", :content "...", :ms 8, :verified true}
{:name "/spike/seg/v...", :version "v...", :content "...",
 :bytes 720, :segments 12, :ms 61, :verified true}
```

Verification modes (the same policy engine as the spike):

- `:key`: pin the raw Ed25519 public key and check the signature over the
  signed portion.
- `:trust`: fetch `<key-name>/self`, validate the certificate, then verify
  the Data signature and enforce KeyLocator = pinned key name. For
  segmented fetch, every segment is verified this way.

Unverified and verified runs of the demo app (`spike/public/reframe/`):

![ndn-reframe demo, unverified](docs/images/reframe-unverified.png)

![ndn-reframe demo, trust verified](docs/images/reframe-trust.png)

Implementation notes: NDNts is bundled by esbuild into a runtime script
that exposes `window.NDN` (the Closure compiler cannot process NDNts'
ES2022 class syntax), and the effects read those globals. The demo view is
rendered with plain DOM after every event; the effects themselves are
rendering-agnostic, so applications can use reagent views as usual.

---

## 7. A complete application: Corkboard

Corkboard (`corkboard/`) is a notice-board application built to show how
application logic is represented across a JVM server and a browser client.
The full story is `corkboard/README.md`; the essence:

| Logic | Where | File | Becomes |
|---|---|---|---|
| the note model, validation rules, name scheme, wire encoding, display helpers | **shared** | `corkboard/model.cljc` | bytecode on the JVM *and* JavaScript in the browser, from one source |
| storage, routes, signing, the two serving loops | server | `corkboard/server.clj` | JVM bytecode |
| interaction state, events, DOM | client | `corkboard/client.cljs` | JavaScript |

The one shared file is the point: the client's compose form and the
server's write path run the *same* `validate-note` function, the client
fetches names produced by the same functions the server matches (via
ndn-ring), and every wire object is encoded by the same `json-str`. Only
parsing is platform-specific (data.json on the JVM, JSON.parse in the
browser), and one `now-ts` uses reader conditionals.

The route table is compiled once and served twice, over NDN and HTTP:

```clojure
(def routes
  [["/"        {:get {:handler index-handler}}]
   ["/:topic"  {:get {:handler topic-handler}
                :post {:handler post-handler}}]])
```

Writes travel as POST Interests: ApplicationParameters carry the JSON
note, the name carries a unique suffix (so the content store can never
answer a POST from cached GET data) plus the ParamsSha256DigestComponent
that NDNts requires, and the answer is verified against the pinned server
key like every read.

![Corkboard topic view](docs/images/corkboard-notes.png)

![Corkboard client-side validation](docs/images/corkboard-validation.png)

Verified in the browser: index and topic fetches with trust verification,
a note posted from the compose form that appears in the list after the
verified refresh, and client-side rejection with exactly the server's
validation messages. The HTTP mirror serves the same data on 18083.

---

## 8. Testing

One command runs every automated layer:

```bash
cd ~/Documents/ndn-clojure/spike && ./test-stack.sh
```

| Layer | What it verifies |
|---|---|
| 1 | icn-clj unit + integration suite: 43 tests, 153 assertions (codecs, names, security, segmentation, stream faces, trust) |
| 2 | forwarder reachable (NDNd, started detached) |
| 3 | segmented object fetched through NDNd (720 B / 12 segments) |
| 4 | three-certificate chain verified against a pinned anchor (app Data via the forwarder, certificates direct) |
| 5 | browser demo instructions (see above) |

The script is idempotent: it reuses running producers and starts what is
missing (`SEG_PORT`, `CHAIN_PORT` override the ports). Negative tests are
manual: stop the segmented producer and click a fetch to exercise the
timeout/error path, or pass a wrong trust key to fail the bootstrap.

---

## 9. Wire-format lessons worth keeping

- **VarNumbers are not varints.** Types and lengths use the 253-style
  encoding (`<253` one byte, else `0xFD`+2 bytes, ...), big-endian; NNIs
  are separate minimal big-endian octets.
- **UDP faces speak NDNLPv2.** NDNd wraps packets in LpPackets on UDP
  faces; unwrap the Fragment before parsing, and accept bare packets back.
- **The signed portion includes SignatureInfo.** Signing only
  Name+MetaInfo+Content passes a forwarder that does not verify, but fails
  in NDNts.
- **FinalBlockId is a NameComponent.** Its TLV-VALUE wraps the NNI as a
  nested component (Spec v0.3). A raw NNI value is accepted by NDNd but
  rejected by NDNts; NNI-in-length is rejected by NDNd.
- **Bind to IPv4 explicitly.** macOS otherwise binds the producer's UDP
  socket on IPv6 and misses the forwarder's datagrams
  (`-J-Djava.net.preferIPv4Stack=true`).
- **The content store is a trust hazard.** Cached Data from an earlier
  producer instance carries stale KeyLocators and versions. Use exact
  `/latest` pointers and MustBeFresh on pointer and application Interests.
- **NDNd v1.5.3 drops ValidityPeriod** (unrecognized critical TLV 253):
  certificates bypass the forwarder until it grows support.
- **Name components are byte arrays.** Compare by content, never with `=`.
- **Typed name components must round-trip their type.** NDNts requires a
  ParamsSha256DigestComponent in the name of any Interest with
  ApplicationParameters (computed over the AppParameters TLV via
  `interest.updateParamsDigest()`), and matches the Data answer by typed
  name equality, so producers must echo the component type (wire TLV
  0x0208), not just the value.
- **`rf/reg-fx` takes exactly two arguments.** A docstring between the
  keyword and the handler silently becomes the handler.

---

## 10. Where everything lives

- Feasibility assessment: `NDN-Clojure-Feasibility.md`
- Platform: `icn-clj/` (published, [github.com/dku/icn-clj](https://github.com/dku/icn-clj))
- Browser spike: `spike/` (`run.sh` / `stop.sh` / `status.sh`, measurements in `spike/MEASUREMENTS.md`)
- Test harness: `spike/test-stack.sh`
- Ring adapter: `ndn-ring/` (`demo.sh`)
- re-frame effects: `ndn-reframe/` (`npm run build`, then `spike/public/reframe/`)
- Complete app (shared-logic demo): `corkboard/` (`-M:cork-server`, `npm run build`, then `spike/public/corkboard/`)
- Technical report (design, examples, verification): `TECH-REPORT.md`
- Everything together: [github.com/dku/icn-clj-web](https://github.com/dku/icn-clj-web) (the work root is the repo; `icn-clj` is a submodule; `scripts/build-demos.sh` builds and deploys the browser demos)
- This document: `NDN-Clojure-Stack.md` with `docs/images/`
