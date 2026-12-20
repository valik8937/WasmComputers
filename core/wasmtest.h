#ifndef WASMTEST_HOST_H
#define WASMTEST_HOST_H

/*
 * wasmtest.h -- SINGLE-FILE drop-in header for the wasmtest host ABI.
 * Copy this one file next to your .c/.cpp program and use:
 *     #include "wasmtest.h"
 * No -I flags, no extra directories needed. This is an identical copy of
 * include/wasmtest/host.h (the canonical header used by core.c).
 *
 * wasmtest host ABI for freestanding C/C++ programs compiled to WebAssembly
 * and run by the wasmtest mod (ComputerRuntime, Chicory).
 *
 * Link/imports: every function below is imported from the "env" module.
 * Programs must export a `run` function and a linear memory named "memory":
 *
 *   __attribute__((export_name("run")))
 *   void run(void) { ... }
 *
 * Build example (no libc needed):
 *
 *   clang --target=wasm32-unknown-unknown -Os -nostdlib -fno-builtin \
 *       -Wl,--no-entry -Wl,--export=run -Wl,--strip-all \
 *       -Icore/include -o prog.wasm prog.c
 *
 * The header is C++ compatible (extern "C" guarded) and needs no libc
 * headers; size_t/int types come from the compiler's freestanding headers.
 */

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Mark a function as the exported entry point selected by the runtime. */
#define WT_EXPORT_RUN __attribute__((export_name("run")))

/* ------------------------------------------------------------------ */
/* Raw host imports (module "env"). Prefer the wasm_* wrappers below.  */
/* ------------------------------------------------------------------ */

__attribute__((import_module("env"), import_name("print")))
void wasm_env_print(int ptr, int len);
__attribute__((import_module("env"), import_name("argc")))
int wasm_env_argc(void);
__attribute__((import_module("env"), import_name("argv")))
int wasm_env_argv(int index, int buf, int cap);
__attribute__((import_module("env"), import_name("fs_read")))
int wasm_env_fs_read(int name_ptr, int name_len, int buf, int cap);
__attribute__((import_module("env"), import_name("fs_write")))
int wasm_env_fs_write(int name_ptr, int name_len, int data_ptr, int data_len);
__attribute__((import_module("env"), import_name("fs_count")))
int wasm_env_fs_count(void);
__attribute__((import_module("env"), import_name("fs_list")))
int wasm_env_fs_list(int index, int buf, int cap);

__attribute__((import_module("env"), import_name("fs_open")))
int wasm_env_fs_open(int path_ptr, int path_len, int flags);
__attribute__((import_module("env"), import_name("fd_read")))
int wasm_env_fd_read(int fd, int buf, int len);
__attribute__((import_module("env"), import_name("fd_write")))
int wasm_env_fd_write(int fd, int buf, int len);
__attribute__((import_module("env"), import_name("fs_seek")))
int wasm_env_fs_seek(int fd, int offset, int whence);
__attribute__((import_module("env"), import_name("fd_close")))
int wasm_env_fd_close(int fd);
__attribute__((import_module("env"), import_name("fs_stat")))
int wasm_env_fs_stat(int path_ptr, int path_len, int buf, int cap);
__attribute__((import_module("env"), import_name("fs_readdir")))
int wasm_env_fs_readdir(int path_ptr, int path_len, int buf, int cap);
__attribute__((import_module("env"), import_name("fs_mkdir")))
int wasm_env_fs_mkdir(int path_ptr, int path_len);
__attribute__((import_module("env"), import_name("fs_unlink")))
int wasm_env_fs_unlink(int path_ptr, int path_len);
__attribute__((import_module("env"), import_name("fs_rename")))
int wasm_env_fs_rename(int src_ptr, int src_len, int dst_ptr, int dst_len);

__attribute__((import_module("env"), import_name("clock_ms")))
long long wasm_env_clock_ms(void);
__attribute__((import_module("env"), import_name("sleep_ms")))
int wasm_env_sleep_ms(int ms);
__attribute__((import_module("env"), import_name("cwd_get")))
int wasm_env_cwd_get(int buf, int cap);
__attribute__((import_module("env"), import_name("cwd_set")))
int wasm_env_cwd_set(int path_ptr, int path_len);

__attribute__((import_module("env"), import_name("sys_exec")))
int wasm_env_sys_exec(int path_ptr, int path_len, int argv_ptr, int argc);
__attribute__((import_module("env"), import_name("sys_compile_wat")))
int wasm_env_sys_compile_wat(int src_ptr, int src_len, int dst_ptr, int dst_len,
                             int err_ptr, int err_cap);

__attribute__((import_module("env"), import_name("dev_count")))
int wasm_env_dev_count(void);
__attribute__((import_module("env"), import_name("dev_info")))
int wasm_env_dev_info(int slot, int out_ptr, int cap);
__attribute__((import_module("env"), import_name("dev_ioctl")))
int wasm_env_dev_ioctl(int slot, int cmd, int req_ptr, int req_len,
                       int resp_ptr, int resp_cap);
__attribute__((import_module("env"), import_name("dev_poll")))
int wasm_env_dev_poll(int slot, int out_ptr, int cap);

/* ------------------------------------------------------------------ */
/* Constants                                                           */
/* ------------------------------------------------------------------ */

/* fs_open flags */
#define WT_OPEN_READ 1
#define WT_OPEN_WRITE 2
#define WT_OPEN_CREATE 4
#define WT_OPEN_TRUNC 8
#define WT_OPEN_APPEND 16

/* fs_seek whence values */
#define WT_SEEK_SET 0
#define WT_SEEK_CUR 1
#define WT_SEEK_END 2

/* Peripheral bus: stable negative error codes returned by dev_* syscalls. */
#define WT_ERR_NO_DEVICE (-1)
#define WT_ERR_UNSUPPORTED (-2)
#define WT_ERR_BUFFER_TOO_SMALL (-3)
#define WT_ERR_INVALID_ARG (-4)

/* Peripheral device types (dev_info "type=" field). */
#define WT_DEV_DISK 1
#define WT_DEV_RADIO 2
#define WT_DEV_NET 3
#define WT_DEV_REDSTONE 4

/* DiskDevice ioctl commands (8-byte little-endian responses). */
#define WT_DISK_GET_CAPACITY 1
#define WT_DISK_GET_USED 2
#define WT_DISK_GET_MOUNT 3

/* RadioDevice ioctl commands. */
#define WT_RADIO_SET_CHANNEL 1
#define WT_RADIO_GET_CHANNEL 2
#define WT_RADIO_SEND 3

/* NetDevice ioctl commands and download states. */
#define WT_NET_HTTP_GET 1
#define WT_NET_GET_STATUS 2
#define WT_NET_READ_BODY 3
#define WT_NET_GET_ERROR 4
#define WT_NET_STATE_IDLE 0
#define WT_NET_STATE_RUNNING 1
#define WT_NET_STATE_DONE 2
#define WT_NET_STATE_FAILED 3
#define WT_NET_ERR_DISABLED (-10)
#define WT_NET_ERR_BLOCKED (-11)
#define WT_NET_ERR_RATE_LIMITED (-12)
#define WT_NET_ERR_BUSY (-13)

/* Maximum sys_exec nesting depth supported by the runtime. */
#define WT_MAX_EXEC_DEPTH 4

/* ------------------------------------------------------------------ */
/* Small freestanding helpers                                          */
/* ------------------------------------------------------------------ */

static inline int wt_len(const char *s) {
    int n = 0;
    while (s && s[n]) n++;
    return n;
}

static inline void wt_zero(char *buf, int cap) {
    for (int i = 0; i < cap; i++) buf[i] = 0;
}

static inline int wt_ptr(const void *p) {
    return (int)(unsigned)(uintptr_t)p;
}

/* ------------------------------------------------------------------ */
/* Wrappers taking ordinary C strings                                  */
/* ------------------------------------------------------------------ */

static inline void wasm_print(const char *text) {
    wasm_env_print(wt_ptr(text), wt_len(text));
}

static inline void wasm_print_len(const char *text, int len) {
    wasm_env_print(wt_ptr(text), len);
}

/* Copies argv[index] into buf and NUL-terminates it. Returns bytes copied. */
static inline int wasm_get_arg(int index, char *buf, int cap) {
    if (cap <= 0) return WT_ERR_INVALID_ARG;
    wt_zero(buf, cap);
    int len = wasm_env_argv(index, wt_ptr(buf), cap - 1);
    if (len >= 0 && len < cap) buf[len] = 0;
    return len;
}

/* Whole-file helpers (legacy env.fs_read/fs_write semantics). */
static inline int wasm_write_file(const char *path, const void *data, int len) {
    return wasm_env_fs_write(wt_ptr(path), wt_len(path), wt_ptr(data), len);
}

static inline int wasm_read_file(const char *path, void *buf, int cap) {
    return wasm_env_fs_read(wt_ptr(path), wt_len(path), wt_ptr(buf), cap);
}

/* Descriptor based file I/O. */
static inline int wasm_open(const char *path, int flags) {
    return wasm_env_fs_open(wt_ptr(path), wt_len(path), flags);
}

static inline int wasm_read(int fd, void *buf, int len) {
    return wasm_env_fd_read(fd, wt_ptr(buf), len);
}

static inline int wasm_write(int fd, const void *data, int len) {
    return wasm_env_fd_write(fd, wt_ptr(data), len);
}

static inline int wasm_seek(int fd, int offset, int whence) {
    return wasm_env_fs_seek(fd, offset, whence);
}

static inline int wasm_close(int fd) {
    return wasm_env_fd_close(fd);
}

/* Parses the host fs_stat text ("size=N dir=M\n"). Returns 0 on success.
 * Anchored parsing: the size must follow the leading "size=" and the dir
 * flag must follow " dir=", so file names containing similar substrings
 * can never be mistaken for the flag. */
static inline int wasm_stat(const char *path, int *size_out, int *is_dir_out) {
    char buf[64];
    wt_zero(buf, sizeof(buf));
    int len = wasm_env_fs_stat(wt_ptr(path), wt_len(path), wt_ptr(buf),
                               (int)sizeof(buf) - 1);
    if (len < 0) return len;
    int size = 0;
    int is_dir = 0;
    if (buf[0] == 's' && buf[1] == 'i' && buf[2] == 'z' && buf[3] == 'e' && buf[4] == '=') {
        int j = 5;
        while (buf[j] >= '0' && buf[j] <= '9') {
            size = size * 10 + (buf[j] - '0');
            j++;
        }
    }
    for (int i = 0; buf[i] && buf[i + 1]; i++) {
        if (buf[i] == ' ' && buf[i + 1] == 'd' && buf[i + 2] == 'i'
                && buf[i + 3] == 'r' && buf[i + 4] == '=') {
            int j = i + 5;
            while (buf[j] >= '0' && buf[j] <= '9') {
                is_dir = is_dir * 10 + (buf[j] - '0');
                j++;
            }
            break;
        }
    }
    if (size_out) *size_out = size;
    if (is_dir_out) *is_dir_out = is_dir;
    return 0;
}

/* Writes newline-separated entry names into buf (NUL-terminated). */
static inline int wasm_readdir(const char *path, char *buf, int cap) {
    if (cap <= 0) return WT_ERR_INVALID_ARG;
    wt_zero(buf, cap);
    int len = wasm_env_fs_readdir(wt_ptr(path), wt_len(path), wt_ptr(buf), cap - 1);
    if (len >= 0 && len < cap) buf[len] = 0;
    return len;
}

static inline int wasm_mkdir(const char *path) {
    return wasm_env_fs_mkdir(wt_ptr(path), wt_len(path));
}

/* Unlinks a file or an empty directory (rmdir semantics). */
static inline int wasm_unlink(const char *path) {
    return wasm_env_fs_unlink(wt_ptr(path), wt_len(path));
}

static inline int wasm_rename(const char *src, const char *dst) {
    return wasm_env_fs_rename(wt_ptr(src), wt_len(src), wt_ptr(dst), wt_len(dst));
}

static inline long long wasm_clock_ms(void) {
    return wasm_env_clock_ms();
}

/* Sleeps; returns 0 or WT_ERR_INVALID_ARG, and fails promptly (negative
   result via the host cancelling the run) when the run is cancelled. */
static inline int wasm_sleep_ms(int ms) {
    return wasm_env_sleep_ms(ms);
}

/* Copies the working directory into buf (NUL-terminated). */
static inline int wasm_cwd_get(char *buf, int cap) {
    if (cap <= 0) return WT_ERR_INVALID_ARG;
    wt_zero(buf, cap);
    int len = wasm_env_cwd_get(wt_ptr(buf), cap - 1);
    if (len >= 0 && len < cap) buf[len] = 0;
    return len;
}

static inline int wasm_cwd_set(const char *path) {
    return wasm_env_cwd_set(wt_ptr(path), wt_len(path));
}

/*
 * Runs another program (content-based: \0asm runs directly, WAT text is
 * compiled in memory). argv entries are NUL-terminated strings; pass
 * argc == 0 for just the program path. Returns 0 on success, -1 when the
 * program is missing or the exec depth cap (WT_MAX_EXEC_DEPTH) is hit,
 * and -2 when the child program itself fails.
 */
static inline int wasm_exec(const char *path, char *const argv[], int argc) {
    static int32_t ptrs[64];
    if (argc < 0 || argc > 64) return WT_ERR_INVALID_ARG;
    for (int i = 0; i < argc; i++) {
        ptrs[i] = (int32_t)(unsigned)(uintptr_t)argv[i];
    }
    return wasm_env_sys_exec(wt_ptr(path), wt_len(path), wt_ptr(ptrs), argc);
}

/*
 * Compiles a WAT file to a binary module on disk (atomic replace).
 * Returns 0 on success; on failure err_buf receives the (NUL-terminated)
 * error text: -1 source missing, -2 parse error, -3 quota/destination.
 */
static inline int wasm_compile_wat(const char *src, const char *dst,
                                   char *err_buf, int err_cap) {
    if (err_cap > 0) wt_zero(err_buf, err_cap);
    int cap = err_cap > 0 ? err_cap - 1 : 0;
    return wasm_env_sys_compile_wat(wt_ptr(src), wt_len(src),
                                    wt_ptr(dst), wt_len(dst),
                                    wt_ptr(err_buf), cap);
}

/* ------------------------------------------------------------------ */
/* Peripheral bus wrappers                                             */
/* ------------------------------------------------------------------ */

static inline int wasm_dev_count(void) {
    return wasm_env_dev_count();
}

/* Writes "type=N name=... abi=N status=N\n" into buf (NUL-terminated). */
static inline int wasm_dev_info(int slot, char *buf, int cap) {
    if (cap <= 0) return WT_ERR_INVALID_ARG;
    wt_zero(buf, cap);
    int len = wasm_env_dev_info(slot, wt_ptr(buf), cap - 1);
    if (len >= 0 && len < cap) buf[len] = 0;
    return len;
}

static inline int wasm_dev_ioctl(int slot, int cmd,
                                 const void *req, int req_len,
                                 void *resp, int resp_cap) {
    return wasm_env_dev_ioctl(slot, cmd, wt_ptr(req), req_len,
                              wt_ptr(resp), resp_cap);
}

/* Non-blocking event read: 0 = no event, negative = WT_ERR_* code. */
static inline int wasm_dev_poll(int slot, void *out, int cap) {
    return wasm_env_dev_poll(slot, wt_ptr(out), cap);
}

#ifdef __cplusplus
}
#endif

#endif /* WASMTEST_HOST_H */
