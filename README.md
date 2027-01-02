# The NDN Clojure Stack

A framework for building Information-Centric Networking (ICN) applications
in Clojure and ClojureScript: a protocol platform (`icn-clj`), a Ring/Reitit
adapter that serves one route table over HTTP and NDN (`ndn-ring`),
re-frame effects for the browser (`ndn-reframe`), a complete shared-logic
demo application (`corkboard`), and a browser spike against a real forwarder
(`spike`).

The full picture, with code examples and browser screenshots, is
[NDN-Clojure-Stack.md](NDN-Clojure-Stack.md); the feasibility assessment is
[NDN-Clojure-Feasibility.md](NDN-Clojure-Feasibility.md). A self-contained
[technical report](TECH-REPORT.md) describes the design with examples and
reports the verification results.

## Components

| Directory | What it is |
|---|---|
| `icn-clj/` | The platform: an NDN protocol implementation in Clojure (TLV, names, packets, security, certificates, trust, segmentation, UDP/stream faces). A git **submodule** of [github.com/dku/icn-clj](https://github.com/dku/icn-clj); the other projects depend on it via `:local/root "../icn-clj"` |
| `spike/` | The browser spike: NDNts in Chromium, NDNd as forwarder, a Clojure producer. `run.sh`/`stop.sh`, measurements in `MEASUREMENTS.md`, TLV debugging tools in `debug/` |
| `ndn-ring/` | The Ring/Reitit adapter: one route table, served over NDN and HTTP. Demo: `RING_PORT=17378 ./demo.sh` |
| `ndn-reframe/` | re-frame effects `:ndn/fetch`, `:ndn/fetch-segmented`, `:ndn/post` with certificate-chain trust verification (NDNts bundled by esbuild) |
| `corkboard/` | The complete demo application: a notice board whose domain logic lives in one shared `.cljc` file compiled into the JVM server and the browser client. Its README explains the shared-logic representation story |
| `docs/` | Screenshots used by the stack document |
| `scripts/` | `build-demos.sh`: build and deploy the browser demos into `spike/public/` |

`clj-ndn/` was the historical scaffold that became `icn-clj`. It is superseded
and not part of the repository (the local directory still exists in the work
root if you want to look at it).

## Quick start

```bash
git clone --recurse-submodules https://github.com/dku/icn-clj-web.git
cd icn-clj-web

# build the three browser demos (needs npm + clojure; deploy into spike/public)
scripts/build-demos.sh

# forwarder + spike demo
cd spike && ./run.sh            # NDNd (16363), ws (19696), page on 18081

# the corkboard application
cd ../corkboard && clojure -J-Djava.net.preferIPv4Stack=true -M:cork-server 17380
# route: NDN_CLIENT_TRANSPORT=unix://$PWD/../spike/ndnd.sock \
#        $HOME/Documents/ndn-ice/bin/ndnd fw route-add \
#        prefix=/cork face=udp4://127.0.0.1:17380 origin=255
# page:  http://localhost:18081/corkboard/   HTTP mirror: http://127.0.0.1:18083/

# every automated layer (unit tests, segmented through NDNd, chain trust)
cd ../spike && ./test-stack.sh
```

The forwarder binary is NDNd from [dku/icn-ice](https://github.com/dku/icn-ice)
(default `$HOME/Documents/ndn-ice/bin/ndnd`, override with `NDND`).

## Demo keys

The demo applications ship with generated demo keys so their key names are
stable and match the pinned trust configuration:

- ndn-ring: `ndn-ring/demo-key.edn` (key name `/spike/ring/KEY/712ce07c`)
- corkboard: `corkboard/cork-key.edn` (key name `/cork/KEY/31816f75`)

These are demo-only credentials, not secrets.

## Ports

NDNd UDP/TCP 16363, WebSocket 19696, spike page 18081; spike producer 17373,
ndn-ring demo 17378 (+HTTP 18082), corkboard 17380 (+HTTP 18083), icn-clj
segmented demo 17379, chain demo 17377. See the stack document for details.

## License

MIT, see the individual projects.
