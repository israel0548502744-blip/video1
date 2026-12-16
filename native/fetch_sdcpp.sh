#!/usr/bin/env bash
# Fetches stable-diffusion.cpp (MIT) at a pinned commit, with only the ggml submodule
# (the other submodules, such as cutlass and the web UI, are not needed on the phone).
set -euo pipefail
COMMIT=25168e5e7ed004ebe3de90a877b0b1bd98217a91
DEST="${1:-$(cd "$(dirname "$0")/.." && pwd)/android/app/src/main/cpp/third_party/sdcpp}"
if [ -f "$DEST/.vidzy_commit" ] && [ "$(cat "$DEST/.vidzy_commit")" = "$COMMIT" ]; then exit 0; fi
rm -rf "$DEST"; mkdir -p "$DEST"
git -C "$DEST" init -q
git -C "$DEST" remote add origin https://github.com/leejet/stable-diffusion.cpp
git -C "$DEST" fetch -q --depth 1 origin "$COMMIT"
git -C "$DEST" checkout -q FETCH_HEAD
git -C "$DEST" submodule update -q --init --depth 1 ggml
echo "$COMMIT" > "$DEST/.vidzy_commit"
echo "stable-diffusion.cpp $COMMIT ready in $DEST"
