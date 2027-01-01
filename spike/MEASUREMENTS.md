# Day 5 Measurements

2026-12-31. Loopback, macOS, NDNd v1.5.3, Clojure producer, NDNts consumer
(Node 25 with the same WebCrypto Ed25519 path the browser uses).

## Latency

Full path with certificate bootstrap (`trust` mode): one cold certificate
fetch (11.0 ms), then 100 iterations of discovery + Data. `raw` = pinned key
verification, `none` = no verification. HTTP baseline fetches the same 86-byte
content from the local page server.

| Path | Phase | min | p50 | p95 | max | mean |
|---|---:|---:|---:|---:|---:|
| trust | cert (cold, once) | - | - | - | - | 11.0 ms |
| trust | `/latest` discovery | 0.15 | 0.21 | 0.50 | 1.41 | 0.27 ms |
| trust | Data (exact name) | 0.16 | 0.21 | 0.52 | 0.87 | 0.25 ms |
| raw | `/latest` discovery | 0.15 | 0.21 | 0.30 | 3.01 | 0.25 ms |
| raw | Data | 0.15 | 0.21 | 0.41 | 0.63 | 0.23 ms |
| none | `/latest` discovery | 0.09 | 0.13 | 0.26 | 2.91 | 0.18 ms |
| none | Data | 0.09 | 0.13 | 0.22 | 0.44 | 0.14 ms |
| producer | Data (CS miss, cold name) | 1.67 | 1.82 | 5.11 | 5.11 | 2.57 ms |
| http | GET 86-byte file | 0.38 | 1.10 | 2.30 | 3.91 | 1.22 ms |

Concurrency (10 parallel runs, each discovery + Data):

| Mode | total | per-run mean |
|---|---:|---:|
| trust | 2.35 ms | 2.10 ms |
| raw | 1.89 ms | 1.75 ms |
| none | 1.46 ms | 1.28 ms |
| http | 4.21 ms | 3.04 ms |

## Verification cost

Ed25519 verification adds roughly 0.08 ms per Data at p50 (0.13 to 0.21 ms)
on the cached path. The full trust bootstrap costs one 11 ms certificate
fetch plus ~0.08 ms per packet after that.

## Wire sizes

| Packet | Bytes |
|---|---:|
| Interest `/spike/clj/latest` | 30 |
| Interest `/spike/clj/<version>` | 38 |
| Interest `/spike/clj/KEY/<kid>/self` | 45 |
| Data `/spike/clj/latest` (signed) | 148 |
| Data `/spike/clj/<version>` (signed, 86-byte payload) | 228 |
| Certificate Data | 234 |

The signature overhead per Data object: 64-byte Ed25519 signature value, a
~40-byte SignatureInfo with KeyLocator, and the NDN packet headers. No TLS
handshake per request, no cookies, no HTTP headers on the data path.

## Forwarder and producer load

- NDNd content store after all runs: 17 entries, 699 hits, 18 misses. The
  misses are the certificate fetch, the first discovery and Data fetch of
  each run, and the five cold probes.
- Producer CPU sampled during the sequential runs: 0.0% (idle once the cache
  is warm; the Clojure process only handles CS misses).
- The five forced producer-path fetches (CS miss, Ed25519 signing in Clojure
  on every request): 1.67 to 5.11 ms.

## Notes

- All numbers are loopback. The comparison to HTTP is against the same
  machine's static server; a remote network changes both sides.
- The `none` and `raw` numbers are dominated by content-store hits. The
  producer path (CS miss) is the realistic cost of fresh content: ~2 ms on
  loopback.
- The benchmark consumer is Node, not the browser. The browser adds page
  overhead but the NDN stack and WebCrypto are the same code.
