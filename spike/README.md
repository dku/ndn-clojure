# NDN Spike: Browser to NDNd to Clojure

Status: Day 1 and Day 2 working, 2026-12-31.

This spike proves the end-to-end path for the Clojure/ClojureScript NDN plan. A
real browser fetches NDN Data objects through NDNd over a WebSocket face, with
no HTTP API on the data path. Day 1 used the `ndnd put` tool as the producer.
Day 2 replaced it with a Clojure producer speaking NDN TLV directly over a UDP
face.

## What it proves

- NDNd v1.5.3 serves a WebSocket face at `ws://127.0.0.1:19696`.
- NDNts runs in a real browser and fetches Data over that face.
- A Clojure program can act as an NDN producer: it parses Interests, encodes
  Data packets, and answers over a UDP face to NDNd.
- The page is served from `http://localhost`, which the browser treats as a
  secure context; `window.isSecureContext` is true and `crypto.subtle` exists.
- The only HTTP requests are the page shell and the JavaScript bundle. The Data
  itself never goes through `fetch` or XHR.
- NDNd caches the Data and the second fetch is faster than the first.
- The spike uses ports `16363`, `19696`, `17373`, and `18081`, so it does not
  disturb the running NDN-ICE stack on `6363` and `8080`.

## Architecture

```
Browser (NDNts, WebSocket)
  |
  | ws://127.0.0.1:19696
  v
NDNd v1.5.3 (forwarder, content store)
  |  unix://.../ndnd.sock        |  udp4://127.0.0.1:17373
  v                              v
ndnd put (static producers)     Clojure producer (spike.producer)
/spike/hello, /spike/fresh      /spike/clj
```

The HTTP server only delivers `index.html` and `bundle.js`. The Data path is
NDN from the browser to NDNd, and NDNd forwards Interests to the producer that
registered the prefix.

## Ports and paths

| Purpose | Value |
|---|---|
| NDNd UDP/TCP unicast | `127.0.0.1:16363` |
| NDNd WebSocket | `ws://127.0.0.1:19696` |
| NDNd Unix socket | `./ndnd.sock` |
| Clojure producer UDP | `udp4://127.0.0.1:17373` |
| HTTP page server | `http://127.0.0.1:18081` |
| NDN names | `/spike/hello`, `/spike/fresh` (ndnd put), `/spike/clj` (Clojure) |

`ndnd put` and the Clojure producer both append a version component to the Data
name. The page expresses `CanBePrefix` Interests, so it does not need to know
the version in advance.

## Quick start

```bash
cd /Users/dku/Documents/ndn-clojure/spike
./run.sh
```

Open one of these in a browser:

- `http://localhost:18081/?name=/spike/clj` (Clojure producer)
- `http://localhost:18081/?name=/spike/fresh` (ndnd put)
- `http://localhost:18081/` (uses `/spike/hello`)

The page fetches the object twice automatically. The first fetch misses the
forwarder's content store; the second should be a cache hit.

Stop everything:

```bash
./stop.sh
```

Show forwarder state:

```bash
./status.sh
```

## Files

| File | Purpose |
|---|---|
| `run.sh` | Start NDNd, both static producers, the Clojure producer and its route, and the HTTP server |
| `stop.sh` | Stop the spike processes by PID and by command-line fallback |
| `status.sh` | Print NDNd status, routes, CS counters, and log tails |
| `ndnd.yml` | NDNd configuration for this spike |
| `producer/src/spike/producer.clj` | The Clojure NDN producer: TLV codec, UDP face, `/spike/clj` |
| `producer/deps.edn` | Clojure project definition |
| `producer/dev_dump.clj` | Offline helper that prints the Data packet hex |
| `src/main.js` | NDNts consumer, WebSocket face, two fetches |
| `public/index.html` | Page shell |
| `public/bundle.js` | esbuild bundle of `src/main.js` and NDNts |
| `debug/` | Packet hex parser, signature checker, Node consumer probes |
| `put-hello.log`, `put-fresh.log` | Static producer logs with the versioned names |
| `producer.log` | Clojure producer log: every Interest and Data |
| `http.log` | HTTP access log; should show only page assets |
| `ndnd.log` | Forwarder log |

Rebuild the bundle after changing `src/main.js`:

```bash
npm install
npm run build
```

## Measured results

### Day 1: ndnd put producer

```
STATUS: ok: 1.6 ms then 0.6 ms
RESULTS: [{"label":"first","ms":1.6,"name":"/8=spike/8=fresh/54=.../50=%00",...},
          {"label":"second","ms":0.6,...}]
SECURE_CONTEXT: True
RESOURCES: ["http://localhost:18081/bundle.js"]
```

HTTP access log: only `GET /?name=/spike/fresh` and `GET /bundle.js`, no Data
request. NDNd counters went from `nInInterests=9` to `15`, CS `hits=2->5`,
`misses=5->8`, `entries=5->8`.

### Day 2: Clojure producer

Cold run right after `./run.sh`:

```
STATUS: ok: 66.9 ms then 1.1 ms
RESULTS: [{"label":"first","ms":66.9,"name":"/8=spike/8=clj/8=v1798730902713",
           "bytes":71,"content":"hello from Clojure over NDN\nversion=v1798730902713\ninterest=/spike/clj\n"},
          {"label":"second","ms":1.1,"name":"/8=spike/8=clj/8=v1798730902713",...}]
SECURE_CONTEXT: True
RESOURCES: ["http://localhost:18081/bundle.js"]
```

The first 66.9 ms includes the content-store miss and the Clojure answer; the
second fetch is a 1.1 ms cache hit. The producer log shows the Interest and the
Data:

```
>I /spike/clj (CanBePrefix)
<D /spike/clj/v1798730902713 150 bytes
```

The HTTP access log contains no request for the Data.

## Wire format lessons from Day 2

These four mistakes were found and fixed while making the Clojure producer talk
to NDNd and NDNts. They are the pitfalls anyone reimplementing NDN TLV will hit:

1. **VarNumber is not the 7-bit style varint.** NDN TLV types and lengths use
   the 253-style encoding: one byte below 253, otherwise `0xFD` + 2 bytes,
   `0xFE` + 4 bytes, `0xFF` + 8 bytes. The old 7-bit varint produced packets
   that NDNd and NDNts both rejected.
2. **Name is TLV type 7, NameComponent is type 8.** Using 8 for the Name makes
   the parser silently skip it.
3. **NDNd's UDP face sends NDNLPv2 frames.** An incoming datagram is an
   `LpPacket` (type 100) whose `Fragment` (type 80) carries the Interest. The
   producer must unwrap it. Replies may be bare Data packets; NDNd accepts
   them.
4. **Bind the UDP socket to IPv4.** A Java `DatagramSocket` bound to
   `127.0.0.1` on macOS otherwise ends up on an IPv6 socket that never receives
   NDNd's IPv4 datagrams. Run with
   `-J-Djava.net.preferIPv4Stack=true`.
5. **Clojure byte overflow.** `(byte 234)` throws; use `unchecked-byte` when
   writing non-ASCII octets such as `FreshnessPeriod = 60000`.

The producer signs with Ed25519 (SignatureType 5). The signed portion is the
Data TLV value up to SignatureValue: Name + MetaInfo + Content + SignatureInfo.
Note that SignatureInfo IS part of the signed portion, which is easy to get
wrong when porting from DigestSha256.

### Day 3: Ed25519 key signatures and browser verification

The producer now signs with Ed25519 (SignatureType 5) and puts a KeyLocator
with the key name in SignatureInfo. The signing key persists in
`producer/ndn-key.edn` across restarts; the public key hex and key name are
printed at startup:

```
KeyName /spike/clj/KEY/758b9699
PublicKey 742aff5ddd2d334885c92014e6a2569b826c4d58c1b75dc363983bfb46cf85a4
```

Pin the key by appending `&key=<hex>` to the page URL:

```
http://localhost:18081/?name=/spike/clj&key=742aff5ddd2d334885c92014e6a2569b826c4d58c1b75dc363983bfb46cf85a4
```

Measured with the correct key pinned:

```
STATUS: ok: 18.7 ms then 1.3 ms
RESULTS: [{...,"verified":true}, {...,"verified":true}]
VERIFY:  [{"tamperRejected":true}]
LOG:
  <D /8=spike/8=clj/8=v... (71 bytes, 18.7 ms) [signature verified]
  tampered Data rejected: Ed25519 signature mismatch
  <D /8=spike/8=clj/8=v... (71 bytes, 1.3 ms) [signature verified]
```

Three checks in the page:

1. Correct key: both fetches are verified before the content is accepted.
2. Tamper test: the page re-encodes the received Data, flips one byte of the
   Content, decodes the tampered packet, and verifies it again. It must be
   rejected, and it is.
3. Wrong key: pinning a different 32-byte key makes `consume` fail with
   `Data verify failed: Ed25519 signature mismatch` and no content is shown.

Without a `key` parameter the page still fetches unverified, which is the Day
2 behavior.

### Day 4: certificates and a minimal trust model

The producer now publishes a self-signed certificate as Data under
`/spike/clj/KEY/<key-id>/self/<version>` (MetaInfo `ContentType = KEY(2)`,
content = the SPKI DER of the public key, signed by the key itself with
KeyLocator = the certificate name). It also publishes a discovery record
`/spike/clj/latest` whose content is the current version string.

Pin the key NAME instead of the raw key:

```
http://localhost:18081/?name=/spike/clj&trust=/spike/clj/KEY/758b9699
```

The browser then: fetches the certificate, checks its name shape
(`<key>/self/<version>`) and ContentType, verifies its self-signature with the
embedded key, and enforces a KeyLocator policy (Data must be signed by exactly
that key). It resolves the current version via the signed `/spike/clj/latest`
discovery record and fetches the exact versioned name. Measured:

```
STATUS: ok: 2.5 ms then 0.7 ms
TRUSTINFO: [{"trust":"/spike/clj/KEY/758b9699",
             "certName":"/8=spike/8=clj/8=KEY/8=758b9699/8=self/8=v1798733096685","ok":true}]
VERIFY: [{"tamperRejected":true}]
LOG:
  <D cert .../self/v1798733096685 (44 bytes)
  cert self-signature ok; policy: KeyLocator must be /spike/clj/KEY/758b9699
  <D latest /8=spike/8=clj/8=latest -> version v1798733096685 (2.0 ms, signature verified)
  <D /8=spike/8=clj/8=v1798733096685 (86 bytes, 2.5 ms) [signature verified]
  tampered Data rejected: Ed25519 signature mismatch
```

Negative checks: a wrong key-id (`?trust=/spike/clj/KEY/deadbeef`) finds no
certificate and fails; the raw-key mode (`?key=<hex>`) and the no-verifier mode
still work; the static `/spike/fresh` page still works.

The discovery pattern exists for a reason: a `CanBePrefix` Interest for
`/spike/clj` is satisfied by ANY cached descendant, including the certificate
under `/spike/clj/KEY/...`. Fetching the version pointer first and then the
exact versioned name avoids that collision. The producer also refuses to
answer app-data requests under the `KEY` namespace.

### Wire format lessons from Day 4

6. **NNI must be 1, 2, 4, or 8 octets.** NDNd accepts any minimal length, but
   NDNts rejects a 3-octet value; `FreshnessPeriod = 3600000` must be encoded
   as 4 octets (`00 36 EE 80`).
7. **Certificates under a data prefix collide with CanBePrefix fetches.** Put
   the `KEY` namespace under the app prefix (NDN convention), but have
   consumers use the `/latest` discovery record plus exact versioned names,
   and never answer `KEY`-shaped names with app data.
8. **NDNts Name components print as typed (`8=self`).** Compare with
   `component.text`, not `component.toString()`.

### Day 5: measurements and decision

`bench/` holds the harness: `bench.js` (NDN modes none/raw/trust, sequential
and concurrent), `http-baseline.js` (same content over HTTP), and
`cold-probe.js` (forced CS-miss producer path). Full numbers in
`MEASUREMENTS.md`; the decision memo is `DECISION.md` (verdict: GO for the
`clj-ndn` core plus the Ring/Reitit adapter, no full HTTP replacement).

Headlines: cached NDN fetch p50 0.13-0.21 ms vs HTTP 1.10 ms; producer path
(CS miss, Ed25519 sign per request) ~2 ms; certificate bootstrap 11 ms once;
Ed25519 verification ~0.08 ms per object; 10 concurrent consumers 1.3-2.1 ms
vs HTTP 3.0 ms. Wire sizes: Interest 30-45 B, signed Data 148-234 B
(86-byte payload).

## Environment quirk: NDNd SIGTERM

NDNd repeatedly received a SIGTERM 15 s to 2 min after `run.sh`, always from
the spawning shell's session (the Hermes terminal backend reaps session
children); java and python processes survived because they were started
differently, and a fully detached NDNd survives indefinitely. `run.sh` now starts NDNd through `detach.py` (fork + `setsid`), which fixes it.

## What is not done yet

- No certificate chain beyond self-signed, no revocation, no NDNCERT, no
  validity period checks, no trust schema file.
- The trust anchor is still the pinned key NAME passed in the URL; a real app
  would configure trust anchors out of band (as the NDN apps do).
- No Interest signatures, encryption, or replay protection.
- WebSocket only; no WebTransport or HTTP/3.
- No Ring, Reitit, re-frame, or ClojureScript integration. The page is plain
  JavaScript on purpose, to isolate the transport.

## Next

The decision memo (`DECISION.md`) says GO with a narrow scope:

1. Extract the spike producer's TLV codec into a `clj-ndn` core library
   (codec, Name, Interest, Data, LP unwrap, Ed25519, faces, producer and
   consumer with retransmission and segmentation).
2. Ring + Reitit adapter: route-to-name mapping, handler per resource,
   Interest parameters validation.
3. re-frame `:ndn/fetch` effect over NDNts with the trust policy.
4. A demo CRUD app as named, signed, versioned objects.

Out of scope for now: NDNCERT, revocation, encryption, Interest signatures,
WebTransport/HTTP3.
