/* Minimal WASM-OS program in freestanding C++ using core/include/wasmtest/host.h.
 * The header is extern "C" guarded, so the same ABI works from C++.
 *
 * Build (from the repo root, no downloads):
 *   clang++ --target=wasm32-unknown-unknown -Os -nostdlib -fno-builtin \
 *       -fno-exceptions -fno-rtti \
 *       -Wl,--no-entry -Wl,--export=run -Wl,--strip-all \
 *       -Icore/include -o hello_cpp.wasm core/examples/hello.cpp
 */
#include "wasmtest/host.h"

namespace {

void print_int(int v) {
    char tmp[16];
    int pos = 0;
    unsigned int mag = v < 0 ? (unsigned int)(-(v + 1)) + 1U : (unsigned int)v;
    if (v < 0) wasm_print("-");
    char rev[16];
    int r = 0;
    if (mag == 0) rev[r++] = '0';
    while (mag > 0) {
        rev[r++] = static_cast<char>('0' + static_cast<int>(mag % 10U));
        mag /= 10U;
    }
    while (r > 0) tmp[pos++] = rev[--r];
    tmp[pos] = 0;
    wasm_print(tmp);
}

} // namespace

extern "C" WT_EXPORT_RUN
void run() {
    wasm_print("hello from C++\n");

    const char *message = "written by hello.cpp\n";
    if (wasm_write_file("hello_cpp.txt", message, wt_len(message)) == 0) {
        wasm_print("wrote hello_cpp.txt\n");
    }

    int size = 0;
    int is_dir = 0;
    if (wasm_stat("hello_cpp.txt", &size, &is_dir) == 0) {
        wasm_print("size=");
        print_int(size);
        wasm_print(" dir=");
        print_int(is_dir);
        wasm_print("\n");
    }

    wasm_print("devices: ");
    print_int(wasm_dev_count());
    wasm_print("\n");
}
