#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
NDND="${NDND:-$HOME/Documents/ndn-ice/bin/ndnd}"
SPIKE_SOCK="$HOME/Documents/ndn-clojure/spike/ndnd.sock"
RING_PORT="${RING_PORT:-17375}"

if [ ! -S "$SPIKE_SOCK" ]; then
  echo "Spike NDNd is not running. Start it first:" >&2
  echo "  cd $HOME/Documents/ndn-clojure/spike && ./run.sh" >&2
  exit 1
fi

pkill -f "clojure.main -m demo" 2>/dev/null || true
sleep 1

(
  cd "$ROOT"
  nohup clojure -J-Djava.net.preferIPv4Stack=true -M:demo "$RING_PORT" > demo.log 2>&1 &
  echo $! > demo.pid
)

for _ in $(seq 1 50); do
  lsof -nP -iUDP:"$RING_PORT" 2>/dev/null | grep -q java && break
  sleep 0.2
done

NDN_CLIENT_TRANSPORT="unix://$SPIKE_SOCK" "$NDND" fw route-remove \
  prefix=/spike/ring >/dev/null 2>&1 || true
NDN_CLIENT_TRANSPORT="unix://$SPIKE_SOCK" "$NDND" fw route-add \
  prefix=/spike/ring face="udp4://127.0.0.1:$RING_PORT" >/dev/null 2>&1 || true

cat <<EOF
ndn-ring demo is up.

  NDN:  /spike/ring via NDNd
        browser: http://localhost:18081/?name=/spike/ring/api/notes
        check:  clojure -J-Djava.net.preferIPv4Stack=true -M -m check
  HTTP: http://127.0.0.1:18082/api/notes
  Logs: demo.log   Stop: pkill -f 'clojure.main -m demo'
EOF
