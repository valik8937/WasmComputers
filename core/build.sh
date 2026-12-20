#!/bin/sh
# Builds core.wasm (freestanding, no libc) from core.c with the locally
# installed clang + wasm-ld. No downloads. Output is committed to the mod
# resources so normal Gradle builds do not need a C toolchain.
set -eu
cd "$(dirname "$0")"
OUT="../src/main/resources/assets/wasmtest/rom/core.wasm"
clang --target=wasm32-unknown-unknown -Os -nostdlib -fno-builtin \
    -Wl,--no-entry \
    -Wl,--export=run \
    -Wl,--strip-all \
    -o "$OUT" core.c
ls -l "$OUT"
