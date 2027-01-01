#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
NDND="${NDND:-$HOME/Documents/ndn-ice/bin/ndnd}"
TRANSPORT="unix://$ROOT/ndnd.sock"
HTTP_PORT="${HTTP_PORT:-18081}"

"$ROOT/stop.sh" >/dev/null 2>&1 || true

cd "$ROOT"

# NDNd must survive the spawning shell: Hermes's terminal session cleanup has
# been observed SIGTERM-ing session children (ndnd binary only, ~15s-2min
# after run.sh). Start it fully detached in its own session.
python3 "$ROOT/detach.py" "$ROOT" "$ROOT/ndnd.log" "$NDND" fw run ndnd.yml
pgrep -f "ndnd fw run ndnd.yml" | head -1 > ndnd.pid

for _ in $(seq 1 100); do
  [ -S "$ROOT/ndnd.sock" ] && break
  sleep 0.2
done
if [ ! -S "$ROOT/ndnd.sock" ]; then
  echo "NDNd did not create $ROOT/ndnd.sock" >&2
  tail -20 "$ROOT/ndnd.log" >&2 || true
  exit 1
fi

printf 'hello NDN from a static producer\n' > payload.txt
printf 'fresh Data for the browser cache test\n' > payload-fresh.txt

nohup env NDN_CLIENT_TRANSPORT="$TRANSPORT" "$NDND" put /spike/hello \
  < payload.txt > put-hello.log 2>&1 &
echo $! > put-hello.pid

nohup env NDN_CLIENT_TRANSPORT="$TRANSPORT" "$NDND" put /spike/fresh \
  < payload-fresh.txt > put-fresh.log 2>&1 &
echo $! > put-fresh.pid

for _ in $(seq 1 50); do
  if env NDN_CLIENT_TRANSPORT="$TRANSPORT" "$NDND" fw route-list 2>/dev/null \
      | grep -q '/spike/fresh'; then
    break
  fi
  sleep 0.2
done

# Clojure producer on /spike/clj over a UDP face.
if command -v clojure >/dev/null 2>&1; then
  (
    cd "$ROOT/producer"
    nohup clojure -J-Djava.net.preferIPv4Stack=true -M -m spike.producer \
      > "$ROOT/producer.log" 2>&1 &
    echo $! > "$ROOT/producer.pid"
  )
  for _ in $(seq 1 100); do
    if lsof -nP -iUDP:17373 2>/dev/null | grep -q java; then
      break
    fi
    sleep 0.2
  done
  env NDN_CLIENT_TRANSPORT="$TRANSPORT" "$NDND" fw route-add \
    prefix=/spike/clj face=udp4://127.0.0.1:17373 >/dev/null 2>&1 || true
fi

nohup python3 -m http.server "$HTTP_PORT" --bind 127.0.0.1 \
  --directory "$ROOT/public" > "$ROOT/http.log" 2>&1 &
echo $! > http.pid

cat <<EOF
NDN spike is up.

  page:  http://localhost:$HTTP_PORT/?name=/spike/fresh   (ndnd put producer)
  page:  http://localhost:$HTTP_PORT/?name=/spike/clj     (Clojure producer)
  page:  http://localhost:$HTTP_PORT/                     (defaults to /spike/hello)
  ws:    ws://127.0.0.1:19696
  ndnd:  $TRANSPORT

Logs: ndnd.log, put-hello.log, put-fresh.log, producer.log, http.log
Stop: ./stop.sh
EOF
