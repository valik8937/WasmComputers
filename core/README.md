# core.wasm — BusyBox-style WASM-OS command binary

Freestanding C (`core.c`, no libc) using only the `env` host ABI of
`ComputerRuntime`. Dispatch is by `argv[0]`:

- `boot` — banner + autostart of `/mnt/ssd/boot.wasm` when present
- `sh <line>` — parse and run one command line (used by the terminal)
- `<applet> ...` — direct BusyBox-style applet invocation

Rebuild (requires local `clang` + `wasm-ld`, nothing is downloaded):

```sh
./core/build.sh
```

The produced binary is committed at
`src/main/resources/assets/wasmtest/rom/core.wasm` and loaded onto fresh
BIOS flash drives as `/mnt/bios/core.wasm` by `DriveStorage`.

## Writing your own programs (C / C++ headers)

`core/include/wasmtest/host.h` is the complete `env` host ABI as a
freestanding header: raw imports plus string-based wrappers
(`wasm_print`, `wasm_open`/`wasm_read`/`wasm_write`, `wasm_stat`,
`wasm_cwd_get/set`, `wasm_exec`, `wasm_compile_wat`, `wasm_dev_*`),
constants for open flags/devices/ioctl commands, and `WT_EXPORT_RUN`
for the exported entry point. No libc headers are required.

Single-file variant: copy `core/wasmtest.h` next to your program and
use `#include "wasmtest.h"` — no `-I` flags needed at all (identical
copy of `include/wasmtest/host.h`).

Compile your program the same way (from the repo root):

```sh
clang --target=wasm32-unknown-unknown -Os -nostdlib -fno-builtin \
    -Wl,--no-entry -Wl,--export=run -Wl,--strip-all \
    -Icore/include -o prog.wasm prog.c
```

Minimal examples: `core/examples/hello.c` and `core/examples/hello.cpp`
(print, file write/read, argv, stat, device count). Drop the resulting
`.wasm` file on a mounted drive and run it with `./prog.wasm` in the
terminal, or compile it from WAT with the in-game `wat2wasm` command.
