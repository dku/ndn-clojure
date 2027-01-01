#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

for f in ndnd.pid put-hello.pid put-fresh.pid producer.pid http.pid; do
  if [ -f "$ROOT/$f" ]; then
    pid="$(cat "$ROOT/$f")"
    kill "$pid" 2>/dev/null || true
    rm -f "$ROOT/$f"
  fi
done

# Fallbacks for processes started manually before the scripts existed.
pkill -f "ndnd fw run ndnd.yml" 2>/dev/null || true
pkill -f "ndnd put /spike/hello" 2>/dev/null || true
pkill -f "ndnd put /spike/fresh" 2>/dev/null || true
pkill -f "clojure.*spike.producer" 2>/dev/null || true
pkill -f "http.server 18080" 2>/dev/null || true
pkill -f "http.server 18081" 2>/dev/null || true

rm -f "$ROOT/ndnd.sock"
