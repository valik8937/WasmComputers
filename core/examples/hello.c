/* Minimal WASM-OS program in freestanding C using core/include/wasmtest/host.h.
 *
 * Build (from the repo root, no downloads):
 *   clang --target=wasm32-unknown-unknown -Os -nostdlib -fno-builtin \
 *       -Wl,--no-entry -Wl,--export=run -Wl,--strip-all \
 *       -Icore/include -o hello.wasm core/examples/hello.c
 */
#include "wasmtest/host.h"

static void print_int(int v) {
    char tmp[16];
    int pos = 0;
    unsigned int mag;
    if (v < 0) {
        wasm_print("-");
        mag = (unsigned int)(-(v + 1)) + 1U;
    } else {
        mag = (unsigned int)v;
    }
    char rev[16];
    int r = 0;
    if (mag == 0) rev[r++] = '0';
    while (mag > 0) {
        rev[r++] = (char)('0' + (int)(mag % 10U));
        mag /= 10U;
    }
    while (r > 0) tmp[pos++] = rev[--r];
    tmp[pos] = 0;
    wasm_print(tmp);
}

WT_EXPORT_RUN
void run(void) {
    wasm_print("hello from C\n");

    const char *message = "written by hello.c\n";
    if (wasm_write_file("hello.txt", message, wt_len(message)) == 0) {
        wasm_print("wrote hello.txt\n");
    }

    char buf[128];
    int n = wasm_read_file("hello.txt", buf, (int)sizeof(buf) - 1);
    if (n >= 0) {
        buf[n] = 0;
        wasm_print("read back: ");
        wasm_print(buf);
    }

    int argc = wasm_env_argc();
    for (int i = 1; i < argc; i++) {
        char arg[128];
        if (wasm_get_arg(i, arg, sizeof(arg)) >= 0) {
            wasm_print("arg: ");
            wasm_print(arg);
            wasm_print("\n");
        }
    }

    wasm_print("devices: ");
    print_int(wasm_dev_count());
    wasm_print("\n");
}
