#!/usr/bin/env bash
# Fetches stable-diffusion.cpp (MIT) at a pinned commit, with only the ggml submodule
# (the other submodules, such as cutlass and the web UI, are not needed on the phone),
# and the Khronos OpenCL headers (Apache 2.0) for the experimental GPU option. Only the headers:
# the OpenCL driver itself is the phone's own, opened at run time (see vidzy_opencl_loader.cpp).
set -euo pipefail
COMMIT=25168e5e7ed004ebe3de90a877b0b1bd98217a91
CL_HEADERS_COMMIT=2e30669d48718fd460f085b4b35b160dad51ce9d  # OpenCL-Headers v2025.06.13
THIRD="$(cd "$(dirname "$0")/.." && pwd)/android/app/src/main/cpp/third_party"
DEST="${1:-$THIRD/sdcpp}"
CL_DEST="${2:-$THIRD/opencl-headers}"

if ! { [ -f "$CL_DEST/.vidzy_commit" ] && [ "$(cat "$CL_DEST/.vidzy_commit")" = "$CL_HEADERS_COMMIT" ]; }; then
  rm -rf "$CL_DEST"; mkdir -p "$CL_DEST"
  git -C "$CL_DEST" init -q
  git -C "$CL_DEST" remote add origin https://github.com/KhronosGroup/OpenCL-Headers
  git -C "$CL_DEST" fetch -q --depth 1 origin "$CL_HEADERS_COMMIT"
  git -C "$CL_DEST" checkout -q FETCH_HEAD
  echo "$CL_HEADERS_COMMIT" > "$CL_DEST/.vidzy_commit"
  echo "OpenCL-Headers $CL_HEADERS_COMMIT ready in $CL_DEST"
fi

if [ -f "$DEST/.vidzy_commit" ] && [ "$(cat "$DEST/.vidzy_commit")" = "$COMMIT" ]; then exit 0; fi
rm -rf "$DEST"; mkdir -p "$DEST"
git -C "$DEST" init -q
git -C "$DEST" remote add origin https://github.com/leejet/stable-diffusion.cpp
git -C "$DEST" fetch -q --depth 1 origin "$COMMIT"
git -C "$DEST" checkout -q FETCH_HEAD
git -C "$DEST" submodule update -q --init --depth 1 ggml
echo "$COMMIT" > "$DEST/.vidzy_commit"
echo "stable-diffusion.cpp $COMMIT ready in $DEST"
