# ndn-reframe

The re-frame effects `:ndn/fetch` and `:ndn/fetch-segmented` for
ClojureScript: fetch named Data (or a whole segmented object) from a browser
via NDNts, optionally verified, and get the result back as re-frame events.

## The effect

```clojure
(rf/reg-event-fx
 ::fetch-notes
 (fn [{db :db} [_]]
   {:db (assoc db :status :loading)
    :ndn/fetch {:name (naming/name-uri "/spike/ring" "/api/notes")
                :ws-url "ws://127.0.0.1:19696"
                :on-success [::notes-loaded]   ; dispatched with the result
                :on-error [::notes-error]      ; dispatched with {:message ...}
                :trust "/spike/ring/KEY/712ce07c"}}))
```

Config keys: `:name` (URI), `:ws-url`, `:can-be-prefix?`, `:retx`, `:on-success`
/ `:on-error` (event vectors), and one of `:trust` (pinned key NAME) or `:key`
(pinned raw Ed25519 hex). The result map on success:

```clojure
{:name "/spike/ring/api/notes", :content "...", :ms 5, :verified true}
```

Verification modes (ported from the Day 3/4 spike):

- `:key`: `crypto.subtle` raw-key import + Ed25519 check over the signed
  portion.
- `:trust`: fetch `<key-name>/self`, check the cert name and ContentType,
  verify the self-signature with the embedded SPKI key, then verify Data and
  enforce KeyLocator == the pinned key name (NDN trust bootstrap).

## The segmented effect

```clojure
(rf/reg-event-fx
 ::fetch-object
 (fn [{db :db} [_]]
   {:db (assoc db :seg-status :loading)
    :ndn/fetch-segmented {:name "/spike/seg"
                          :parallel 6
                          :on-success [::seg-loaded]   ; result map below
                          :on-error [::seg-error]
                          :trust "/spike/seg/KEY/11154f51"}}))
```

Result on success:

```clojure
{:name "/spike/seg/v1798743759609", :version "v1798743759609",
 :content "...", :bytes 720, :segments 12, :ms 48, :verified true}
```

Fetch algorithm: an exact Interest for `<name>/latest` resolves the version
(the pointer Data's content is the version string, so the forwarder's content
store can never answer with unrelated descendants like certificates); segment
0 yields the FinalBlockId; the remaining segments are fetched in parallel
(`:parallel` concurrent consumes, same verification mode as `:ndn/fetch`);
contents are concatenated in order. Verified in the browser: 720 bytes in 12
segments in 4.8 ms with per-segment trust verification (`verified=true`),
5.5 ms unverified. `:trust` uses the same certificate bootstrap as
`:ndn/fetch`; `:key` (pinned raw key) also works.

## Architecture

`window.NDN` is provided by an **esbuild runtime bundle**
(`js-runtime/ndn-runtime.mjs`, built first by `npm run build-runtime`), and
the effect reads those globals. This keeps NDNts (ES2022 classes, circular
module references) out of the Closure compiler, which cannot handle it. The
shadow-cljs build then compiles only the re-frame/reagent code.

Build:

```bash
npm install       # installs @ndn/*, react, esbuild, shadow-cljs
npm run build     # runtime bundle + clojure -M:cljs release app
```

Output: `public/js/ndn-runtime.js` (NDNts) + `public/js/main.js` (the app);
`public/index.html` loads both and the demo app renders into `#app`.

## Demo app

Four buttons: `Fetch (unverified)` / `Fetch (trust)` for
`/spike/ring/api/notes` (ndn-ring demo) and `Fetch segmented (unverified)` /
`Fetch segmented (trust)` for the 720-byte `/spike/seg` object
(icn-clj's `-M:seg-producer`). Serve `public/` anywhere (e.g. copy to
`spike/public/reframe/` and open `http://localhost:18081/reframe/`).

Verified in the browser: notes trust mode `verified=true` (~0.5-1.3 ms, cert
bootstrap + KeyLocator policy), plain mode `verified=false` (~0.7 ms);
segmented object 720 bytes / 12 segments, 5.5 ms plain and 4.8 ms with
per-segment verification.

`init` exposes `window.__rf` (the re-frame namespace) so tests can dispatch
events from the console.

Note: the demo app renders with a minimal imperative view (plain
`createElement` after every event via `rf/add-post-event-callback`).
Reagent's ratom-driven re-render proved unreliable under this
React 18/shadow-cljs combination; the effects themselves are
rendering-agnostic, so your own app can use reagent/re-frame views
as usual.

## Tests

`clojure -M:test` runs the shared `ndn-reframe.naming` tests (Clojure side);
the effect itself is verified in the browser as above.

## Gotchas fixed here (keep in mind)

- shadow-cljs on modern JDKs: use the `$aot` classifier artifact and the
  `shadow.cljs.devtools.cli` main namespace.
- The @ndn/* packages resolve "main" (node); esbuild resolves "module"
  (browser). Keep them out of Closure entirely.
- Closure advanced mode aliases namespace objects (`{}.Pd`), which broke
  window hooks; the build uses `:simple`.
- NDNts methods on packets (e.g. `pkt[LLVerify.OP]`) must be called with the
  packet as receiver; extracting them loses `this`.
- Reagent with React 18: use `reagent.dom.client/create-root` + `rdc/render`;
  legacy `reagent.dom/render` did not attach React's event system.
- NDNd 1.5.3 quits entirely when a WebSocket face closes; keep the browser
  on one tab while testing, or restart via the spike `run.sh`.
- FinalBlockId: the TLV-VALUE is a NameComponent wrapping the NNI (Spec
  v0.3). A raw NNI value decodes in NDNd but not NDNts; NNI-in-length
  decodes nowhere. NDNts exposes the parsed FinalBlockId as a Component:
  decode the NNI from `finalBlockId.value` bytes.
- Certificates fetched with CanBePrefix `<key>/self` Interests: the producer
  must answer any name under `<key>/self`, not just the exact
  `<key>/self/<version>` cert name.
