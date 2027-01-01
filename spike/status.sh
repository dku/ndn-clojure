#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
NDND="${NDND:-$HOME/Documents/ndn-ice/bin/ndnd}"
export NDN_CLIENT_TRANSPORT="unix://$ROOT/ndnd.sock"

echo "=== status ==="
"$NDND" fw status
echo
echo "=== routes ==="
"$NDND" fw route-list
echo
echo "=== content store ==="
"$NDND" fw cs-info
echo
echo "=== http access log (last 10) ==="
tail -10 "$ROOT/http.log" 2>/dev/null || true
echo
echo "=== clojure producer log (last 10) ==="
tail -10 "$ROOT/producer.log" 2>/dev/null || true
