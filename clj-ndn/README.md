# clj-ndn

An NDN (Named Data Networking) library for Clojure: NDN Packet Format
Specification v0.3 wire codec, Ed25519 signatures, NDNLPv2 unwrapping, UDP
faces, producers, and consumers.

Extracted from the NDN web spike at `../spike/` and validated against NDNd
v1.5.3 and NDNts in a real browser.

## Status

Scaffold with a working core. Interop-tested against NDNd and NDNts.

## Namespaces

| Namespace | Purpose |
|---|---|
| `clj-ndn.tlv` | VarNumber (253-style), TLV blocks, NNI (1/2/4/8 octets), byte/hex helpers |
| `clj-ndn.name` | Names: components, URI parsing/printing, prefix matching |
| `clj-ndn.packet` | Interest encode/parse, Data build/parse, segmentation |
| `clj-ndn.security` | Ed25519 keys, signing, verification, key names, signers |
| `clj-ndn.cert` | Certificates: self-signed and issuer-signed (`<key>/<issuer-id>/<version>`), ValidityPeriod |
| `clj-ndn.trust` | Chain validation: walk certificates to a pinned anchor, enforce validity and signatures |
| `clj-ndn.lp` | NDNLPv2 LpPacket unwrap/wrap |
| `clj-ndn.face.udp` | UDP face (IPv4, one packet per datagram) |
| `clj-ndn.face.stream` | Unix and TCP stream faces (NDNd framing: one LpPacket TLV per packet, no length prefix) |
| `clj-ndn.producer` | Interest handling and the serving loop |
| `clj-ndn.consumer` | Interest expression with retransmission and verification |
| `clj-ndn.segmented` | Segmented object fetch: discovery + FinalBlockId + reassembly |
| `clj-ndn.core` | Umbrella namespace (loads all of the above) |

## Quick start

```clojure
(require '[clj-ndn.name :as name]
         '[clj-ndn.packet :as pkt]
         '[clj-ndn.security :as sec]
         '[clj-ndn.producer :as producer]
         '[clj-ndn.face.udp :as udp])

(def key-state (sec/generate-key))
(def key-name (sec/key-name ["spike" "clj"] (:pub-bytes key-state)))
(def signer (sec/signer key-state key-name))

(defn handler [{:keys [name]}]
  (when (name/prefix-of? (name/from-uri "/spike/clj") name)
    (pkt/build-data
     {:name name
      :meta {:freshness 60000}
      :content "hello from clj-ndn"
      :signer signer})))

(def socket (udp/open 17373))
(producer/serve! socket handler) ;; blocks forever
```

## Segmented objects

`clj-ndn.segmented/segmented-fetch!` fetches an object published as multiple
Data packets: a CanBePrefix discovery Interest resolves the version, the
FinalBlockId in MetaInfo bounds the fetch, segments are retrieved on parallel
sockets and reassembled in order.

```clojure
(require '[clj-ndn.segmented :as seg] '[clj-ndn.name :as name] '[clj-ndn.face.udp :as udp])
(let [sock (udp/open 0)]
  (seg/segmented-fetch! {:socket sock
                         :host "127.0.0.1" :port 16363  ; the forwarder
                         :name (name/from-uri "/spike/seg")
                         :parallel 4}))
;; => {:prefix [..], :version "v1798737705354", :final-block-id 11,
;;     :segments 12, :content bytes, :verified false}
```

Producers build segment Data with `packet/segmented-data` (one packet per
chunk, FinalBlockId in MetaInfo). Example producer + forwarder check:

```bash
clojure -J-Djava.net.preferIPv4Stack=true -M:seg-producer 17376   # serves /spike/seg
ndnd fw route-add prefix=/spike/seg face=udp4://127.0.0.1:17376
clojure -J-Djava.net.preferIPv4Stack=true -M:seg-check            # through NDNd
```

Measured through the forwarder: 720 bytes in 12 segments, 36.9 ms
(discovery + 11 segment Interests, 4 in flight).

## Stream faces (Unix + TCP)

```clojure
(require '[clj-ndn.face.stream :as stream] '[clj-ndn.consumer :as consumer])

(let [face (stream/open-unix "/path/to/ndnd.sock")]        ; or open-tcp "127.0.0.1" 16363
  (consumer/fetch! {:face face :interest (pkt/encode-interest {...})})
  (stream/close! face))
```

`consumer/fetch!` and `segmented/segmented-fetch!` take either `:socket
:host :port` (UDP) or `:face` / `:face + :face-maker` (stream). Server side:
`stream/serve-socket!` (TCP) and `stream/serve-channel!` (Unix) serve an
accepted connection; `stream/wrap-socket` / `stream/wrap-channel` build faces
around accepted sockets. Verified through NDNd: unix 10.9 ms and tcp both
fetch the UDP producer behind the forwarder.

```bash
clojure -J-Djava.net.preferIPv4Stack=true -M:stream-check
```

Notes: Unix faces are channel-based and non-blocking (macOS
`SocketChannel.socket()` is unsupported for AF_UNIX); read timeouts use a
Selector. TCP faces use blocking sockets with SoTimeout.

## Certificate chains and trust policies

`clj-ndn.cert` issues and parses certificates; `clj-ndn.trust` validates a
Data packet's signature chain up to a pinned anchor:

```clojure
(require '[clj-ndn.trust :as trust])

(def verifier
  (trust/chain-verifier
   {:anchors #{"/site/KEY/24ec6e8e"}           ; pinned ROOT KEY names
    :fetch {:socket sock :host "127.0.0.1" :port 16363
            :retx 1 :timeout-ms 500}           ; where to fetch certificates
    :max-depth 4
    :last-error last-error}))                  ; diagnostics atom

(consumer/fetch! {:socket sock :host "127.0.0.1" :port 16363
                  :interest interest :verifier verifier})
```

The verifier fetches the signer's certificate (from the Data's KeyLocator),
walks issuer KeyLocators up to a self-signed root, checks each certificate's
name shape, ContentType, ValidityPeriod, and signature (cert N signed with
cert N+1's key; the root self-signs), and requires the root's key name to be
anchored. Failures return false (like any rejected Data) and the reason lands
in `:last-error`.

Conventions: cert name `<key>/<issuer-id>/<version>` (`self` = self-signed);
issuer-signed KeyLocator = issuer CERT name, self-signed KeyLocator = own KEY
name; ValidityPeriod = MetaInfo TLV 253 with NotBefore/NotAfter (ISO 8601
compact, UTC).

```bash
clojure -J-Djava.net.preferIPv4Stack=true -M:chain-producer 17377  # root->site->leaf + app Data
clojure -J-Djava.net.preferIPv4Stack=true -M:chain-check /site/KEY/<kid> [app-port] [cert-port]
```

Example verified: app Data through the real forwarder, 3-certificate chain
validated in ~88 ms; wrong anchor rejected. Note: NDNd v1.5.3's decoder drops
Data containing MetaInfo ValidityPeriod (unrecognized critical TLV 253), so
certificates cannot traverse NDNd; fetch them from the producer directly (the
`cert-port` argument) until the forwarder supports TLV 253.

## Run the tests

```bash
cd clj-ndn
clojure -J-Djava.net.preferIPv4Stack=true -M:test
```

The IPv4 flag matters on macOS: the JVM otherwise binds UDP sockets to IPv6
and misses IPv4 datagrams.

## Wire format lessons encoded here

- NDN TLV uses the 253-style VarNumber, not the 7-bit varint.
- Name is TLV type 7; NameComponent is type 8.
- NNI values are 1, 2, 4, or 8 octets; NDNts rejects 3-octet values.
- NDN's Data signed portion is Name + MetaInfo + Content + SignatureInfo.
- NDNd's UDP faces deliver NDNLPv2 LpPackets; replies may be bare Data.
- `CanBePrefix` Interests match any cached descendant, so certificates under
  an app prefix require the `/latest` discovery pattern.

## Roadmap

- Unix stream and TCP faces
- Key chains, certificates beyond self-signed, trust policies
- Segmentation consumer (fetch/reassemble across Interests)
- Ring + Reitit adapter and the re-frame effect (next milestone)
- Interest signatures and payload encryption (later)
