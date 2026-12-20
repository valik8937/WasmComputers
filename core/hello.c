#include "wasmtest.h"

void *memcpy(void *dst, const void *src, size_t n) {
    uint8_t *d = (uint8_t *)dst;
    const uint8_t *s = (const uint8_t *)src;
    for (size_t i = 0; i < n; i++) d[i] = s[i];
    return dst;
}

void *memset(void *dst, int c, size_t n) {
    uint8_t *d = (uint8_t *)dst;
    for (size_t i = 0; i < n; i++) d[i] = (uint8_t)c;
    return dst;
}

static int str_eq(const char *a, const char *b) {
    int i = 0;
    while (a[i] && b[i]) {
        if (a[i] != b[i]) return 0;
        i++;
    }
    return a[i] == b[i];
}

static int parse_u32(const char *s, uint32_t *out) {
    if (!s || !s[0]) return 0;
    uint32_t v = 0;
    for (int i = 0; s[i]; i++) {
        if (s[i] < '0' || s[i] > '9') return 0;
        uint32_t d = (uint32_t)(s[i] - '0');
        if (v > 429496729u || (v == 429496729u && d > 5u)) return 0;
        v = v * 10u + d;
    }
    *out = v;
    return 1;
}

static void print_i32(int v) {
    char out[16];
    int p = 0;
    uint32_t u;
    if (v < 0) {
        wasm_print("-");
        u = (uint32_t)(-(v + 1)) + 1u;
    } else {
        u = (uint32_t)v;
    }
    if (u == 0) {
        out[p++] = '0';
    } else {
        char rev[16];
        int r = 0;
        while (u > 0) {
            rev[r++] = (char)('0' + (u % 10u));
            u /= 10u;
        }
        while (r > 0) out[p++] = rev[--r];
    }
    wasm_print_len(out, p);
}

static int find_radio_slot(void) {
    char info[256];
    int count = wasm_dev_count();
    for (int slot = 0; slot < count; slot++) {
        if (wasm_dev_info(slot, info, (int)sizeof(info)) <= 0) continue;
        if (info[0] == 't' && info[1] == 'y' && info[2] == 'p'
                && info[3] == 'e' && info[4] == '=') {
            int type = 0, any = 0;
            for (int i = 5; info[i] >= '0' && info[i] <= '9'; i++) {
                type = type * 10 + (info[i] - '0');
                any = 1;
            }
            if (any && type == WT_DEV_RADIO) return slot;
        }
    }
    return -1;
}

static void drain_rx(int slot) {
    char pkt[512];
    int got = 0;
    for (int i = 0; i < 16; i++) {
        int n = wasm_dev_poll(slot, pkt, (int)sizeof(pkt));
        if (n < 0) {
            wasm_print("Poll error: ");
            print_i32(n);
            wasm_print("\n");
            return;
        }
        if (n == 0) break;
        got++;
        wasm_print("Received: ");
        wasm_print_len(pkt, n);
        wasm_print("\n");
    }
    if (got == 0) wasm_print("Queue empty.\n");
}

static void wait_rx(int slot, uint32_t wait_ms) {
    char pkt[512];
    wasm_print("Waiting on radio slot ");
    print_i32(slot);
    wasm_print(" for ");
    print_i32((int)wait_ms);
    wasm_print(" ms...\n");

    uint32_t elapsed = 0;
    while (elapsed < wait_ms) {
        int n = wasm_dev_poll(slot, pkt, (int)sizeof(pkt));
        if (n > 0) {
            wasm_print("Received: ");
            wasm_print_len(pkt, n);
            wasm_print("\n");
            return;
        }
        if (n < 0) {
            wasm_print("Poll error: ");
            print_i32(n);
            wasm_print("\n");
            return;
        }
        if (wasm_sleep_ms(50) < 0) return;
        elapsed += 50u;
    }
    wasm_print("Timeout.\n");
}

WT_EXPORT_RUN
void run(void) {
    int slot = find_radio_slot();
    if (slot < 0) {
        wasm_print("No radio card found!\n");
        return;
    }

    int argc = wasm_env_argc();
    char cmd[64];
    cmd[0] = 0;
    if (argc >= 2) wasm_get_arg(1, cmd, (int)sizeof(cmd));

    if (argc < 2 || str_eq(cmd, "rx")) {
        drain_rx(slot);
        return;
    }
    if (str_eq(cmd, "send")) {
        const char *msg = "Привіт, світ!";
        uint8_t resp[64];
        int rc = wasm_dev_ioctl(slot, WT_RADIO_SEND, msg, wt_len(msg),
                                resp, (int)sizeof(resp));
        wasm_print("Sent (rc=");
        print_i32(rc);
        wasm_print("): ");
        wasm_print(msg);
        wasm_print("\n");
        return;
    }
    if (str_eq(cmd, "wait")) {
        uint32_t ms = 3000;
        if (argc >= 3) {
            char arg[32];
            if (wasm_get_arg(2, arg, (int)sizeof(arg)) <= 0 || !parse_u32(arg, &ms)) {
                wasm_print("usage: hello wait [ms]\n");
                return;
            }
        }
        wait_rx(slot, ms);
        return;
    }
    wasm_print("usage: hello [rx | send | wait [ms]]\n");
}