# NDN for Clojure and ClojureScript web apps: feasibility assessment

## Verdict

Yes, but with a specific framing. You can build an NDN-native web stack in Clojure and ClojureScript and reuse the existing frameworks, but you cannot replace HTTP end to end in a standard browser. The browser will still bootstrap the app shell over HTTPS, and NDN will run over WebSocket or WebTransport. What you can replace is the application data plane: request/response RPC, assets, streams, and pub/sub.

The missing piece is a Clojure NDN library. NDNts covers ClojureScript well, but the JVM side has only the archived jNDN [6], so a small `clj-ndn` core is the real engineering work. The good news is that NDN's packet format is small and well specified [28][29]. NDNd already provides a forwarder with WebSocket and HTTP/3 WebTransport faces [9][10], so you do not need to write a forwarder.

Recommended target: an NDN-native data layer, not an HTTP-over-NDN gateway. On the server, start with Ring and Reitit, and use Pedestal when async streaming matters. On the client, start with re-frame, and use Fulcro when the app is naturally a data graph. Use NDNts in the browser [1][4], NDNd at the edge [8], and a new `clj-ndn` library on the server.

## What "replace HTTP" can mean

There are four distinct integration levels. They have very different costs and benefits.

| Level | What runs on the wire | What you keep | What you gain | Assessment |
|---|---|---|---|---|
| L0. HTTP over NDN tunnel | HTTP requests encapsulated in Interests, HTTP responses in Data, through ingress and egress gateways | Entire existing HTTP stack and frameworks | Crossing an NDN-only island; gateway caching | Research deployments exist, but HTTPS is not supported and conversion costs are real [24][26]. Little reason for a normal web app. |
| L1. NDN RPC | Interest/Data as request/response; a Ring adapter maps requests to handlers | Ring-style handlers, routing, coercion | One protocol, signed Data, caching for idempotent reads | Feasible and useful as a compatibility mode, but HTTP semantics must be mapped or dropped. |
| L2. NDN-native data | Named, versioned, segmented, signed objects; producers and consumers; freshness and caching | Clojure frameworks for routing, validation, UI; re-frame or Fulcro for state | In-network caching, provenance, offline, multicast in an NDN domain, data-centric APIs | The interesting and achievable target. |
| L3. Full NDN web | App shell, assets, and APIs all over NDN | A custom browser or extension | No HTTP at all | Requires CCNBrowser-style browser work or an `ndn://` extension [26][27]. Not a standard-browser option. |

The user's phrase "replace HTTP with NDN" usually means L3. What can be built now is L2, with L1 as a migration and compatibility mode.

## The browser constraint is the main limit

Standard browsers do not speak NDN. NDNts and the older ndn-js require a forwarder, and the browser side connects over WebSocket or WebTransport [2][5]. NDN-JS historically required NFD's WebSocket transport [27], and NFD's WebSocket face is listen-only with exactly one NDN packet per WebSocket frame [7]. NDNd goes further: it has a WebSocket listener and an HTTP/3 WebTransport listener [9][10]. NDNts has a `@ndn/quic-transport` package for the WebTransport side [11], and a standalone WebTransport gateway is also available [12]. A complete browser example is documented in the NDNts starter guide [3].

That transport path is workable, but three browser rules still apply:

- WebTransport is available only in a secure context [14]. Secure contexts are HTTPS or loopback addresses [13].
- Web Crypto is available only in a secure context [32]. NDN signatures and key operations in the browser therefore need HTTPS or localhost.
- WebAuthn and Service Workers are also secure-context features [33][34]. A realistic login flow still needs an HTTPS origin.

The consequence is architectural, not cosmetic: the first page load cannot come from NDN in a standard browser. HTTPS serves the app shell; after that, the app can use NDN for data. A service worker could cache the shell and later serve it from NDN-fetched content, but the first visit and the authentication flow remain HTTPS [34].

## What already exists

| Layer | Option | Status and fit |
|---|---|---|
| Browser NDN | NDNts [1][4] | Active TypeScript library for browser and Node, with WebSocket and WebTransport transports, WebCrypto, trust schemas, segmented objects, repositories, and sync protocols [4]. The best base for ClojureScript. |
| Browser NDN | ndn-js [5] | Obsolete; the repository says to use NDNts [5]. Do not build on it. |
| Server NDN | NDNd [8][9] | Active Go implementation, single static binary, NFD-management compatible, WebSocket and HTTP/3 WebTransport listeners [9][10]. Best default forwarder. |
| Server NDN | NFD [7] | Reference C++ forwarder, WebSocket face, ndn-cxx ecosystem. Use it if you need ndn-cxx or the existing C++ FLIC code. |
| Server NDN | jNDN [6] | Java client library, but the repository is archived [6]. Usable for a spike, not a foundation. |
| Clojure server | Ring [15][16] | The HTTP abstraction that most Clojure web stacks share. An NDN adapter can reuse handlers, but Ring is explicitly an HTTP abstraction [16]. |
| Clojure server | Reitit [17] | Data-driven, bidirectional routing for Clojure and ClojureScript, with Ring and Pedestal support [17]. The best route/name mapping layer. |
| Clojure server | Pedestal [18] | Async request handling, SSE and WebSockets as first-class features, interceptor pipeline [18]. Best for streaming and push. |
| ClojureScript | re-frame [19][20] | Mature SPA framework with an explicit effect system; a custom NDN effect is straightforward [20]. |
| ClojureScript | Fulcro [21][22] | Data-driven full-stack framework; the guide explicitly covers writing a custom remote and interfacing with alternate network protocols [22]. |
| ClojureScript build | shadow-cljs [23] | npm integration and browser builds; the natural way to consume NDNts from ClojureScript [23]. |
| Research | CCNBrowser and CCNxTomcat [26] | Native CCN browser and server, including a comparison against HTTP/CCN gateways [26]. Useful prior art and a warning about gateway overhead. |
| Research | NDN.JS [27] | The first browser NDN client, including the `ndn://` experiment [27]. Historical baseline. |
| Research | RESTful ICN [24] | Argues that basic Interest/Data is not sufficient for modern web request parameters and sessions, and proposes reflexive forwarding plus a security context [24]. Essential reading for the session/auth design. |
| Research | Web communication patterns in NDN [25] | Examines multiple ways to run modern web interactions over NDN and concludes that the mapping is not immediately clear [25]. Good checklist of the hard cases. |

I found no maintained Clojure or ClojureScript NDN library. That is both the gap and the opportunity.

## Recommended stack

| Role | Recommendation | Why |
|---|---|---|
| Forwarder | NDNd | Single static binary, active, NFD-management compatible, WebSocket and HTTP/3 WebTransport listeners [9][10]. |
| Browser NDN | NDNts, wrapped in ClojureScript | Active, browser-native TypeScript, WebCrypto, trust schemas, segmentation, sync, WebSocket and WebTransport [1][4][11]. |
| Server NDN | New `clj-ndn` library | No maintained JVM option [6]; a focused Clojure implementation of names, TLV, Interest/Data, faces, producers, consumers, and segments is feasible [28][29]. |
| Web framework | Ring plus Reitit first; Pedestal for streaming | Ring gives the broadest handler compatibility [15]. Reitit gives data-driven CLJC routes and bidirectional name generation [17]. Pedestal gives async, SSE, and WebSockets [18]. |
| Client framework | re-frame first; Fulcro for data-graph apps | re-frame's effect system is an easy NDN seam [20]. Fulcro's custom remote and EQL model fit hierarchical names [21][22]. |
| Build | deps.edn plus shadow-cljs | npm interop for NDNts, fast browser builds, REPL [23]. |
| Assets | FLIC via the existing `ndn-flic` tools, or NDNts segmented objects | FLIC gives verifiable collections and manifests; segmented objects are the simpler baseline [4]. |
| Identity | NDN-ICE RV certificates or NDNCERT; WebAuthn for user login over HTTPS | Reuse the existing testbed CA model where possible; keep standards-based user authentication on HTTPS [33]. |

## Reference architecture

```
Browser (ClojureScript, re-frame or Fulcro)
  |  NDNts: WebSocket (wss) or HTTP/3 WebTransport
  v
NDNd forwarder (edge or local)
  |  TCP or Unix face
  v
Clojure producer (clj-ndn + Ring/Pedestal adapter)
  |  Reitit route data -> name tree -> handlers
  v
Application state / database
```

The app shell is served over HTTPS from a normal static host or CDN. The NDN face is opened after the shell loads. The Clojure producer registers a prefix with NDNd, either statically in the forwarder configuration or through the NFD management protocol; NDNd is management-compatible with NFD [8]. Interests under that prefix are forwarded to the Clojure process, which returns Data. NDNd caches Data according to `FreshnessPeriod`, and the browser side keeps a local repository or in-memory cache.

A naming scheme that supports both immutable and dynamic content:

```
/app/<app>/<version>/assets/<path>/<segment>       immutable, long freshness
/app/<app>/api/<resource>/<id>/<version>           immutable snapshot
/app/<app>/api/<resource>/<id>/latest              short freshness
/app/<app>/live/<topic>/<seq>                      notification stream
/app/<app>/user/<uid>/<capability>/<resource>      private, encrypted
```

Design rules:

- Immutable objects get a version or digest in the name and a long `FreshnessPeriod` [30].
- Mutable views get `latest` names with short freshness and `MustBeFresh` on the consumer side [29][30].
- Large objects are segmented, with `FinalBlockId` and a manifest or a known final segment [30].
- Every Data packet is signed; DigestSha256 is for debugging only, not provenance [31].
- Private data is encrypted at the payload level. NDN signatures provide integrity and provenance, not confidentiality [31].
- Requests with parameters use `ApplicationParameters` and the required parameters digest component [29]. Large request bodies use a two-phase publish-then-reference pattern, which is the same problem reflexive forwarding addresses [24].

## Framework integration in detail

### Ring and Reitit

Ring is an abstraction for HTTP server applications: a handler receives a request map and returns a response map [15][16]. An NDN adapter can synthesize a Ring request from an Interest, call the handler, and turn the response into Data. That is enough to reuse a large amount of handler and middleware code for read-mostly operations.

The friction points are specific:

- Ring's request map is HTTP-shaped. `:scheme` is defined as `:http`, `:https`, `:ws`, or `:wss` [16]; an NDN adapter either uses `:http` as a compatibility value or extends the contract, and middleware may assume HTTP semantics.
- A Ring handler returns one response. An NDN producer must answer a stream of Interests over time. Segmented bodies need a producer object or a `SegmentedBody` protocol, not a single response body.
- Middleware that depends on cookies, sessions, redirects, CORS, content negotiation, or conditional requests will not carry over unchanged. Those mechanisms need NDN equivalents or must be dropped.
- Ring's async API can help, but the adapter is still responsible for Interest lifetimes, retries, and cancellation [16].

Reitit is the best routing layer for this work. Its routes are data, its routing is bidirectional, it works in Clojure and ClojureScript, it supports Ring and Pedestal, and it has pluggable coercion [17]. That means one route definition can produce a server handler and the client-side name for the same resource. For example, a route `/api/orders/:id` can generate `/app/shop/api/orders/<id>/latest`, and the same route data can drive both the producer and the ClojureScript consumer.

### Pedestal

Pedestal is the better choice when the app needs async request handling, server-sent events, WebSockets, or backpressure [18]. Its interceptor chain maps naturally onto an NDN processing pipeline: verify signature, check parameters digest, authorize the name, route, produce Data, sign, segment, and cache. The cost is that Pedestal's request and response records are HTTP-specific, so the adapter has to translate at the boundary, and the framework's HTTP features are not all meaningful.

### Compojure, Luminus, Biff, and HTMX

These are HTTP-centric. Compojure routes are macros, Luminus and Biff assume HTTP middleware and sessions, and HTMX/Datastar expect hypermedia over HTTP verbs and headers. They can sit behind an HTTP-to-NDN gateway for compatibility, but they are not the right foundation for an NDN-native core. Using them would preserve HTTP semantics in the middle and give up most of NDN's advantages.

### re-frame

re-frame's effect system is a clean seam. A handler returns a description of an effect, and the framework performs it [19][20]. A custom `:ndn/fetch` effect can take a name, call NDNts `consume`, and dispatch a success or error event with the Data. Segmented objects are fetched by a dedicated effect that dispatches progress events. Push can be a long-lived Interest or a PSync/SVS subscription that dispatches events as new Data arrives [4].

Advantages: small integration surface, mature ecosystem, easy testing because effects are data. Disadvantages: the app still thinks in request/response events, so NDN's caching and naming benefits must be designed into the effects rather than inherited.

### Fulcro

Fulcro is a data-driven full-stack framework built around EQL queries and a normalized client database [21][22]. EQL queries are trees, and NDN names are hierarchies, so a query such as `[{:orders [:id :total]}]` can be translated into a set of Interests. Fulcro's guide explicitly covers writing a custom remote and interfacing with alternate network protocols [22]. This is conceptually the best fit for a data-centric app, but it is a larger adaptation: the remote must handle multiple Interests, segmentation, caching, and merge semantics.

### ClojureScript build

shadow-cljs is the practical build tool: it integrates npm packages, targets browsers, supports REPL and hot reload, and can consume NDNts directly [23]. A thin ClojureScript namespace can wrap NDNts objects (`Name`, `Interest`, `Data`, `Endpoint`) and expose Clojure-friendly functions. There is no need to reimplement NDN in ClojureScript for the first version; NDNts is the browser stack.

## What maps cleanly, and what does not

| HTTP concept | NDN equivalent | Assessment |
|---|---|---|
| Resource identity | Name | Natural fit. Hierarchical names are the core of NDN [28][29]. |
| GET | Interest for a name; Data returned | Natural fit. |
| Query parameters | `ApplicationParameters` plus parameters digest [29] | Works for small parameters; size is bounded by the Interest and MTU. |
| Large request body | Two-phase request object, or reflexive forwarding | Does not fit in a single Interest; needs a design [24]. |
| Response body | Data `Content`; segmentation and `FinalBlockId` [30] | Natural fit for large objects. |
| Status codes | Application-level envelope, or `NACK` ContentType [30] | No standard HTTP status codes; the app must define its own. |
| Headers | `MetaInfo` plus an application envelope [30] | No standard header model; content negotiation and tracing must be designed. |
| Cookies and sessions | Signed capability tokens, or reflexive-forwarding session state [24] | Must be rebuilt; the RESTful ICN paper treats this as a first-class problem [24]. |
| Redirects | Link object or name indirection | No 3xx semantics. |
| CORS | Trust schema and namespace policy | No browser origin enforcement; security moves to names and keys. |
| TLS | Data signatures for integrity; payload encryption for confidentiality [31] | Signatures do not encrypt; hop-by-hop TLS is not end-to-end through caches. |
| Cache control | `FreshnessPeriod`, `MustBeFresh` [29][30] | Clean and explicit, but only NDN caches honor it. |
| Streaming | Segmented Data, `FinalBlockId` [30] | Natural fit for download; server push needs notification or sync. |
| Server push | Long-lived Interests, PSync, SVS [4] | Possible, but more complex than WebSocket or SSE. |
| WebAuthn | HTTPS origin plus WebAuthn [33] | Cannot be replaced by NDN names in a standard browser. |
| Service worker cache | Browser Cache API, separate from NDN [34] | NDN traffic does not pass through `fetch`, so the service worker does not see it. |

## Merits

- Naming and versioning are first-class. Immutable, versioned names make caching and reproducibility natural [28][30].
- In-network caching and Interest aggregation are real in an NDN domain. They are strongest in a testbed, campus, ISP, or LAN with NDN-aware forwarders [7]. They are weak on the public Internet, where NDN is not deployed, and behind a single unicast browser tunnel. NDN also supports link-layer multicast and name-based mobility, but the browser's unicast tunnel removes most of the multicast benefit, and a network change breaks the tunnel, so the app must re-express Interests after reconnecting [7].
- Per-object signatures provide provenance that survives caching. A cached Data packet can be verified without trusting the cache [31].
- Offline and edge operation are natural. A local repository, a content store, and freshness semantics fit disconnected or intermittent networks better than HTTP request/response.
- The data model is simpler in some ways. There are no cookies, headers, or CORS, and the unit of exchange is a named object. That is attractive for data-centric APIs and for teaching.
- The fit with FLIC and NDN-ICE is strong. FLIC gives verifiable collections and manifests for assets, and the NDN-ICE project already provides browser peers over NDNts and WebSocket, as its README documents. A Clojure web app could be another application on that platform.
- There is genuine research and teaching novelty. A Clojure/ClojureScript NDN web toolkit would fill a real gap, and the evaluation would be publishable.

## Costs and risks

- The browser bootstrap problem is fundamental. The app shell, WebCrypto, WebAuthn, and service workers need HTTPS or localhost [13][32][33][34]. WebTransport has the same requirement [14]. NDN cannot replace the first page load in a standard browser.
- HTTP semantics must be rebuilt. Status codes, headers, sessions, cookies, redirects, content negotiation, CORS, and conditional requests have no direct NDN equivalents. The RESTful ICN paper explicitly argues that basic Interest/Data is not sufficient for request parameters and sessions [24], and the web communication patterns paper documents the ambiguity [25].
- NDN is pull-based. Modern UIs assume server push. Long-lived Interests and sync protocols can do it, but it is additional machinery [4].
- Security is a project in itself. Signatures need key management, certificates, trust schemas, revocation, replay protection, and encryption for private data [31]. Name privacy is an open issue; the RESTful ICN paper notes that ICN lacks name privacy by default [24].
- The ecosystem is small. NDNts is actively maintained but has a very small contributor base [1]. jNDN is archived [6]. There is no maintained Clojure library. NDNd is active, but it is not a web-scale CDN or WAF [8].
- Operations are immature compared with HTTP. There is no standard NDN CDN, WAF, load balancer, or browser network panel. Debugging, metrics, tracing, and incident response need new tooling.
- Performance is not automatically better. Interest and Data overhead, signature verification, segmentation, and WebSocket's TCP head-of-line blocking can hurt. WebTransport over QUIC avoids some of that [11][14], but the right answer is measurement, not assumption.
- Framework mismatch is real. Ring and Pedestal assume HTTP request/response records; middleware and libraries expect HTTP semantics. A compatibility layer is useful but leaks.
- Browser storage and lifecycle constraints apply. Service workers are not a transparent NDN transport [34], and local repositories have quota and eviction behavior.

## Suggested staged plan

### Stage 0: technical spike, 1 to 2 weeks

Run NDNd with both a WebSocket listener and an HTTP/3 WebTransport listener [9][10]. Build a Clojure producer that speaks NDN TLV over a local TCP or Unix face, serves one signed Data object, and logs Interests. Build a ClojureScript page that loads over HTTPS, opens an NDNts face over WebSocket or WebTransport [11], fetches the object, verifies it, and renders it. Measure cold and warm latency, first-byte time, and reliability.

Go/no-go criteria: the browser can fetch signed Data from Clojure through NDNd without HTTP on the data path, and the latency is acceptable for an interactive app.

### Stage 1: `clj-ndn` core and Ring adapter, 4 to 6 weeks

Implement the Clojure side: names and URI parsing, TLV encoding, Interest and Data packets, ECDSA and Ed25519 signatures, a face over TCP/Unix/WebSocket, a producer loop, a consumer with retries and segmentation, and freshness handling [28][29]. Add a Ring adapter and a Reitit route-to-name mapping [16][17]. Build a small CRUD or notes app with GET and small POST requests. Test against NDNd and, if needed, NFD.

### Stage 2: ClojureScript framework integration, 2 to 3 weeks

Add a re-frame `:ndn/fetch` effect and a segmented-object effect [19][20]. Add a local repository or cache on the client. Add offline behavior: serve cached Data when the forwarder is unreachable. Optionally add a Fulcro custom remote [22]. The demo should run with no HTTP data calls.

### Stage 3: security and trust, 3 to 4 weeks

Define the namespace trust model. Issue certificates with NDNCERT or reuse the NDN-ICE root and app certificate model. Add signed Interests with nonces, timestamps, or sequence numbers for replay protection [31]. Add payload encryption for private data. Test key rotation and revocation. This is the stage where most production risk lives.

### Stage 4: FLIC assets and NDN-ICE integration, 2 to 3 weeks

Publish the app bundle as a FLIC collection using the existing `ndn-flic` tools. Fetch and verify the manifest in ClojureScript. If NDN-ICE is the runtime, reuse its gateway, identity, and session model rather than building a second one; the NDN-ICE README documents browser peers over NDNts and WebSocket.

### Stage 5: evaluation and write-up, 2 weeks

Compare HTTP/2 or HTTP/3 with the NDN stack on cold and warm requests, cache hits, multi-user fan-out, mobile handover, and loss. Measure latency, throughput, memory, CPU, and cache hit rate. Write it up as a report or a paper. The evaluation design matters as much as the implementation.

A solid demo is roughly 2 to 3 person-months. A production-grade system with trust, operations, and browser compatibility is closer to 6 to 12 person-months, and the hard parts are security and operations, not the TLV codec.

## Decision points

Before writing code, these choices should be explicit:

1. Is the goal a research prototype, a teaching platform, or a production application? The answer changes the acceptable risk.
2. Is an HTTPS bootstrap acceptable, or must the first page load also be NDN? The latter requires a custom browser or extension.
3. Which application class: asset-heavy, data-centric and collaborative, or CRUD with sessions and payments? NDN is strongest for the first two and weakest for the third.
4. Is NDN-ICE the runtime, or is this a standalone NDNd/NFD deployment?
5. Is FLIC the asset format, or are segmented objects enough for the first version?
6. Is jNDN acceptable as a spike dependency, knowing it is archived [6], or must the server be clean Clojure from day one?
7. Which browsers must work? Chromium supports WebTransport; Firefox and Safari may need the WebSocket path for now [14].
8. What is the trust model: testbed and insecure, or real certificates and NDNCERT?
9. Who operates the forwarder, and where does it sit: laptop, LAN, campus, or public edge?

## Bottom line

Yes, this is feasible and worth doing as a research or platform project. The stack exists: NDNd for forwarding, NDNts for the browser, Ring/Reitit or Pedestal for the server, re-frame or Fulcro for the client, and FLIC for assets. The missing piece is a Clojure NDN library, and that is a manageable, well-specified piece of work.

Do not frame the first milestone as "replace HTTP." Frame it as "replace the application data plane with named, signed, cacheable Data, while keeping HTTPS for the shell and login." That is honest, achievable, and still a significant step beyond HTTP. A full HTTP replacement in standard browsers is a research program, not an implementation task.

The highest-leverage first deliverable is a signed, segmented, cached data API consumed by a ClojureScript SPA through NDNd, with a Ring/Reitit adapter and a re-frame effect, plus a FLIC asset bundle. If that works, the framework integration, trust model, and evaluation can grow from it.

## Sources

[1] https://github.com/yoursunny/NDNts - NDNts: NDN libraries for the Modern Web (GitHub)
[2] https://yoursunny.com/t/2019/NDNts-intro - Introducing NDNts (Junxiao Shi, 2019)
[3] https://yoursunny.com/t/2020/NDNts-webpack-start - Getting Started with NDNts Web Application (2020, updated 2026)
[4] https://ndnts-docs.ndn.today/typedoc/modules - NDNts API modules
[5] https://github.com/named-data/ndn-js - ndn-js (OBSOLETE, use NDNts) GitHub
[6] https://github.com/named-data/jndn - jNDN: NDN Client Library for Java (archived) GitHub
[7] https://named-data.net/techreport/ndn-0021-3-nfd-developer-guide.pdf - NFD Developer's Guide (NDN-0021), WebSocket face
[8] https://github.com/named-data/ndnd - NDNd: Golang NDN protocol stack (GitHub)
[9] https://pkg.go.dev/github.com/named-data/ndnd/fw/face - NDNd fw/face package: WebSocket and HTTP/3 WebTransport listeners
[10] https://pkg.go.dev/github.com/named-data/ndnd/fw/core - NDNd fw/core config: HTTP/3 WebTransport listener settings
[11] https://www.npmjs.com/package/@ndn/quic-transport - @ndn/quic-transport: HTTP/3 WebTransport client transport
[12] https://github.com/yoursunny/NDN-webtrans - NDN HTTP/3 WebTransport gateway
[13] https://developer.mozilla.org/en-US/docs/Web/Security/Secure_Contexts - MDN: Secure contexts
[14] https://developer.mozilla.org/en-US/docs/Web/API/WebTransport_API - MDN: WebTransport API
[15] https://github.com/ring-clojure/ring - Ring: Clojure HTTP server abstraction
[16] https://github.com/ring-clojure/ring/blob/master/SPEC.md - Ring Spec 1.5.1
[17] https://github.com/metosin/reitit - Reitit: data-driven routing for Clojure/Script
[18] https://github.com/pedestal/pedestal - Pedestal server-side libraries
[19] https://github.com/day8/re-frame - re-frame: ClojureScript UI framework
[20] https://day8.github.io/re-frame/EffectfulHandlers - re-frame: Effectful Handlers
[21] https://github.com/fulcrologic/fulcro - Fulcro: data-driven full-stack Clojure/Script
[22] https://book.fulcrologic.com - Fulcro Developer's Guide
[23] https://github.com/thheller/shadow-cljs - shadow-cljs: ClojureScript compiler
[24] https://dl.acm.org/doi/pdf/10.1145/3517212.3558089 - RESTful Information-Centric Networking (ICN 2022)
[25] https://conferences.sigcomm.org/acm-icn/2014/papers/p87.pdf - Communication patterns for web interaction in Named Data Networking (ICN 2014)
[26] https://conferences.sigcomm.org/sigcomm/2015/pdf/papers/p609.pdf - CCNBrowser and CCNxTomcat: native CCN web browser and server (SIGCOMM 2015)
[27] https://irl.cs.ucla.edu/data/files/papers/nomen13-ndnjs.pdf - NDN.JS: A JavaScript Client Library for NDN (2013)
[28] https://named-data.net/doc/NDN-packet-spec/current - NDN Packet Format Specification v0.3
[29] https://named-data.net/doc/NDN-packet-spec/current/interest.html - NDN Interest Packet (v0.3)
[30] https://named-data.net/doc/NDN-packet-spec/current/data.html - NDN Data Packet (v0.3)
[31] https://named-data.net/doc/NDN-packet-spec/current/signature.html - NDN Signature (v0.3)
[32] https://developer.mozilla.org/en-US/docs/Web/API/Web_Crypto_API - MDN: Web Crypto API
[33] https://developer.mozilla.org/en-US/docs/Web/API/Web_Authentication_API - MDN: Web Authentication API (WebAuthn)
[34] https://developer.mozilla.org/en-US/docs/Web/API/Service_Worker_API - MDN: Service Worker API
