# Day 5 Decision Memo

Verdict: **GO**, with a deliberately narrow scope. Build `clj-ndn` (the
Clojure NDN core) and the Ring and Reitit adapter as the next milestone.
Do not attempt full HTTP replacement.

## What the spike proved

1. **The transport works.** A standard browser fetches signed Data from a
   Clojure producer through NDNd over a WebSocket face, with zero HTTP on the
   data path. Verified in a real browser (Days 1 and 2).
2. **The security path works.** Ed25519 Data signatures are produced in
   Clojure and verified in the browser; tampered Data and wrong keys are
   rejected; a self-signed certificate under `/KEY/<key-id>/self` plus the
   `/latest` discovery record gives a working minimal trust model (Days 3 and
   4).
3. **The performance is competitive on this machine.** Cached NDN fetches at
   0.13 to 0.21 ms p50 beat the same-content HTTP fetch (1.10 ms p50); the
   producer path is ~2 ms; certificate bootstrap is one 11 ms fetch. Ed25519
   verification costs ~0.08 ms per object. Ten concurrent consumers finish in
   1.3 to 2.1 ms against 3.0 ms over HTTP.
4. **The missing piece is real and bounded.** No maintained Clojure NDN
   library exists, and the spike's TLV codec (name, Interest, Data, LP
   unwrap, Ed25519) is ~300 lines that already interoperate with NDNd and
   NDNts.

## Why not full HTTP replacement

Confirmed by the browser analysis in the feasibility report and by the spike:

- The first page load and login must stay HTTPS (secure contexts gate
  WebTransport, WebCrypto, WebAuthn, and service workers).
- HTTP semantics (sessions, status codes, redirects, conditional requests,
  CORS) would have to be rebuilt, and the ecosystem (CDNs, WAFs, dev tools)
  stays on HTTP.
- The certificate and discovery flow adds one extra round trip; that is a
  fine price for signed, cacheable objects, but not something to impose on a
  plain GET.

## Scope of the next phase

1. `clj-ndn` core extracted from the spike producer: TLV codec, Name, Interest,
   Data, LP unwrap, Ed25519 signing and verification, UDP/Unix/TCP faces,
   producer and consumer with retransmission, segmentation, and freshness.
2. Ring + Reitit adapter: bidirectional route-to-name mapping, one ring
   handler per resource, Data as the response, Interest parsing and
   parameters-digest validation.
3. A re-frame effect (`:ndn/fetch`) wrapping NDNts consume with the trust
   policy, plus a segmented-object effect.
4. A demo CRUD app (notes) served as named, signed, versioned objects.

Explicitly out of scope for now: NDNCERT, certificate chains and revocation,
payload encryption, Interest signatures, WebTransport/HTTP3, and any change
to the NDNd forwarder.

## Risks

| Risk | Likelihood | Mitigation |
|---|---|---|
| Small ecosystem, we own the stack | Certain | Keep the core small; interop tests against NDNd and NDNts are already in place |
| Trust management grows beyond the spike | High | Namespace policy + pinned anchors is the NDN-standard answer; adopt NDNCERT only if a second tier of keys is needed |
| Framework friction (Ring is HTTP-shaped) | Medium | Start with Pedestal-style interceptor semantics if Ring proves awkward; the adapter is the experiment |
| Browser transport changes (WebSocket vs WebTransport) | Medium | Isolate transport behind the face abstraction; WebTransport is a drop-in listener on NDNd |
| Performance regressions with large objects | Medium | Segmentation plus FLIC (existing ndn-flic assets) are the next benchmark |

## Effort estimate

- `clj-ndn` core: 4 to 6 weeks
- Ring + Reitit adapter: 2 to 3 weeks
- re-frame integration: 1 to 2 weeks
- Demo app + evaluation write-up: 2 to 3 weeks

Total: roughly 9 to 14 weeks of focused work before an evaluation that could
support a paper.
