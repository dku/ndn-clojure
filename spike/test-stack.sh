#!/usr/bin/env bash
# test-stack.sh - end-to-end test harness for the icn-clj / ndn-reframe stack.
#
# Layers:
#   1. icn-clj unit + integration tests (no network)
#   2. forwarder (NDNd) up, detached so it survives this script
#   3. segmented object (720 B / 12 segments) fetched through NDNd
#   4. certificate chain (root -> site -> leaf) verified against a pinned anchor
#   5. browser demo instructions (ndn-reframe :ndn/fetch + :ndn/fetch-segmented)
#
# Idempotent: reuses a running forwarder, seg producer (17379) and chain
# producer (17377); starts what is missing. Ports are overridable via env:
#   SEG_PORT=17379 CHAIN_PORT=17377 ./test-stack.sh
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ICN="$ROOT/../icn-clj"
NDND="${NDND:-$HOME/Documents/ndn-ice/bin/ndnd}"
TRANSPORT="unix://$ROOT/ndnd.sock"
SEG_PORT="${SEG_PORT:-17379}"
CHAIN_PORT="${CHAIN_PORT:-17377}"
export PATH="/opt/homebrew/opt/openjdk/bin:$PATH"
JVM_OPTS="-J-Djava.net.preferIPv4Stack=true"

say()  { printf '\n== %s ==\n' "$*"; }
pass() { printf 'PASS  %s\n' "$*"; }

wait_port() { # wait_port <port> - the producer's java process must own the port
  for _ in $(seq 1 120); do
    lsof -nP -iUDP:"$1" 2>/dev/null | grep -qE "^java[[:space:]]" && return 0
    sleep 0.25
  done
  echo "producer on port $1 did not come up; last log lines:" >&2
  for f in "$ROOT"/*.log; do [ -f "$f" ] && tail -n 5 "$f"; done >&2 || true
  return 1
}

# ---- 1. unit + integration tests -------------------------------------------
say "1/5  icn-clj unit + integration tests"
(cd "$ICN" && clojure $JVM_OPTS -M:test 2>&1 | grep -E "Ran [0-9]+ tests")
pass "unit + integration tests"

# ---- 2. forwarder -----------------------------------------------------------
say "2/5  forwarder (NDNd)"
if [ ! -S "$ROOT/ndnd.sock" ]; then
  python3 "$ROOT/detach.py" "$ROOT" "$ROOT/ndnd.log" "$NDND" fw run ndnd.yml
  for _ in $(seq 1 100); do [ -S "$ROOT/ndnd.sock" ] && break; sleep 0.2; done
  pgrep -f "ndnd fw run ndnd.yml" | head -1 > "$ROOT/ndnd.pid"
fi
env NDN_CLIENT_TRANSPORT="$TRANSPORT" "$NDND" fw status >/dev/null 2>&1
pass "forwarder reachable on $TRANSPORT"

# ---- 3. segmented fetch through the forwarder ------------------------------
say "3/5  segmented fetch (720 B / 12 segments) through NDNd"
env NDN_CLIENT_TRANSPORT="$TRANSPORT" "$NDND" fw route-add \
  prefix=/spike/seg face="udp4://127.0.0.1:$SEG_PORT" origin=255 >/dev/null 2>&1 || true
if ! lsof -nP -iUDP:"$SEG_PORT" 2>/dev/null | grep -qE "^java[[:space:]]"; then
  # detach like NDNd (fork + setsid): producers started from a Hermes-managed
  # shell get SIGTERM'd by the session reaper when the shell exits
  python3 "$ROOT/detach.py" "$ICN" "$ROOT/seg-producer.log" \
    clojure $JVM_OPTS -M:seg-producer "$SEG_PORT"
  wait_port "$SEG_PORT"
fi
(cd "$ICN" && clojure $JVM_OPTS -M:seg-check)
pass "segmented fetch"

# ---- 4. certificate chain + trust policy -----------------------------------
say "4/5  certificate chain verification (root -> site -> leaf)"
if ! lsof -nP -iUDP:"$CHAIN_PORT" 2>/dev/null | grep -qE "^java[[:space:]]"; then
  ICN_ANCHOR_FILE="$ROOT/chain-anchor.txt" python3 "$ROOT/detach.py" "$ICN" \
    "$ROOT/chain-producer.log" clojure $JVM_OPTS -M:chain-producer "$CHAIN_PORT"
  wait_port "$CHAIN_PORT"
fi
env NDN_CLIENT_TRANSPORT="$TRANSPORT" "$NDND" fw route-add \
  prefix=/site face="udp4://127.0.0.1:$CHAIN_PORT" origin=255 >/dev/null 2>&1 || true
ANCHOR=""
for _ in $(seq 1 20); do
  ANCHOR=$(cat "$ROOT/chain-anchor.txt" 2>/dev/null || true)
  [ -n "$ANCHOR" ] && break
  sleep 0.25
done
if [ -z "$ANCHOR" ]; then
  # fallback: parse the producer banner (works when the script started it)
  ANCHOR=$(grep -o 'Trust anchor (root KEY name): .*' "$ROOT/chain-producer.log" \
    | sed 's/.*: //' | head -1)
fi
# app Data goes through the forwarder (16363); certs come straight from the
# producer (NDNd v1.5.3 drops MetaInfo ValidityPeriod, TLV 253).
(cd "$ICN" && clojure $JVM_OPTS -M:chain-check "$ANCHOR" 16363 "$CHAIN_PORT")
pass "chain verification"

# ---- 5. browser demo --------------------------------------------------------
say "5/5  browser demo (ndn-reframe)"
cat <<EOF
Open http://localhost:18081/reframe/ (HTTP server from spike/run.sh; if it
is down: python3 -m http.server 18081 --bind 127.0.0.1 --directory $ROOT/public).

Expected results:

  Fetch (unverified)           Status: :done  verified=false   (~1 ms)
  Fetch (trust)                Status: :done  verified=true    (cert bootstrap)
  Fetch segmented (unverified) Seg status: :done  12 segments  verified=false
  Fetch segmented (trust)      Seg status: :done  12 segments  verified=true

Negative tests:

  kill the seg producer (pkill -f segmented-producer), click a segmented
  fetch -> Seg error: Interest rejected (timeout path).
  restart it (clojure -M:seg-producer 17379 in icn-clj) and it recovers;
  a wrong :trust key name fails the bootstrap with the same error path.
EOF
say "all CLI layers passed"
