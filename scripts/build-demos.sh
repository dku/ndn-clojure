#!/usr/bin/env bash
# build-demos.sh - build the browser demos and deploy them into spike/public/.
# Requires npm (node) and clojure. Idempotent: safe to run repeatedly.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
export PATH="/opt/homebrew/opt/openjdk/bin:$PATH"

build_cljs() { # build_cljs <dir> <deploy-subdir>
  local dir="$1" sub="$2"
  echo "== building $dir =="
  (cd "$ROOT/$dir" && npm install --no-audit --no-fund >/dev/null 2>&1 \
    && npm run build >/dev/null 2>&1)
  mkdir -p "$ROOT/spike/public/$sub/js"
  cp "$ROOT/$dir/public/js/main.js" "$ROOT/$dir/public/js/ndn-runtime.js" \
     "$ROOT/spike/public/$sub/js/"
  cp "$ROOT/$dir/index.html" "$ROOT/spike/public/$sub/"
}

echo "== building spike page bundle =="
(cd "$ROOT/spike" && npm install --no-audit --no-fund >/dev/null 2>&1 \
  && npm run build >/dev/null 2>&1)

build_cljs ndn-reframe reframe
build_cljs corkboard corkboard

echo "== done: demos deployed to $ROOT/spike/public/ =="
