package com.example.wasmtest.computer;

/**
 * Constants for the additive host ABI (see {@code docs/HOST_ABI.md}). All host
 * functions keep the existing v1 imports untouched so legacy modules such as the
 * shipped {@code core.wasm} continue to run unchanged.
 */
public final class HostAbi {
    public static final int ABI_VERSION = 2;

    // ---- Stable negative errno codes ----
    // Every constant below is already negative. Host functions return the constant
    // itself (e.g. ENOENT == -100), never -ENOENT. The whole -100..-199 block is reserved
    // for host errno values; device-specific negative codes must stay outside it.
    public static final int ERRNO_BLOCK_MIN = -199;
    public static final int ERRNO_BLOCK_MAX = -100;

    public static final int ENOENT = -100;
    public static final int EEXIST = -101;
    public static final int ENOSPC = -102;
    public static final int EROFS = -103;
    public static final int EISDIR = -104;
    public static final int ENOTDIR = -105;
    public static final int EINVAL = -106;
    public static final int EBADF = -107;
    public static final int ENAMETOOLONG = -108;
    public static final int EFBIG = -109;
    public static final int EINTR = -110;
    public static final int EFAULT = -111;
    public static final int ENOTEMPTY = -112;
    public static final int EIO = -113;
    public static final int ENODEV = -114;
    public static final int ENOSYS = -115;
    public static final int E2BIG = -116;
    public static final int ERANGE = -117;
    public static final int ETIMEDOUT = -118;
    public static final int EBUSY = -119;

    /** Whether {@code code} belongs to the host-reserved errno block (-100..-199). */
    public static boolean isHostErrno(int code) {
        return code >= ERRNO_BLOCK_MIN && code <= ERRNO_BLOCK_MAX;
    }

    // ---- Limits ----
    /** Maximum path length in UTF-8 bytes accepted by host path imports. */
    public static final int MAX_PATH_BYTES = 256;
    /** Maximum argument count for {@code sys_exec_ex}. */
    public static final int MAX_ARGC = 32;
    /** Maximum total UTF-8 bytes of arguments for {@code sys_exec_ex} (excluding NULs). */
    public static final int MAX_ARGV_BYTES = 8192;
    /** Maximum UTF-8 payload bytes carried by one paste event. */
    public static final int MAX_EVENT_PASTE_BYTES = 4096;
    /** Maximum continuous CPU time (milliseconds) before the spin watchdog fires. */
    public static final long CPU_SPIN_LIMIT_MS = 5000L;
    /** Maximum bytes handled by one host descriptor read/write call (short I/O is allowed). */
    public static final int MAX_IO_CHUNK_BYTES = VirtualFileSystem.MAX_FILE_SIZE;

    // ---- Binary structures ----
    public static final int STAT_SIZE = 16;
    public static final int STAT_FLAG_IS_DIR = 1;
    public static final int STAT_FLAG_WRITABLE = 2;

    public static final int DEV_INFO_SIZE = 80;
    public static final int DEV_INFO_NAME_MAX = 64;

    // ---- Raw event types ----
    public static final int EV_KEY_DOWN = 1;
    public static final int EV_CHAR = 2;
    public static final int EV_PASTE = 3;
    public static final int EV_SCROLL = 4;
    public static final int EV_RESIZE = 5;
    public static final int EV_INTERRUPT = 6;

    public static final int EVENT_HEADER_SIZE = 8;
    /** Largest encoded event: header + a full 4096-byte paste payload (already 4-byte aligned). */
    public static final int MAX_EVENT_BYTES = EVENT_HEADER_SIZE + MAX_EVENT_PASTE_BYTES;

    // ---- GLFW key codes/modifiers carried by EV_KEY_DOWN ----
    public static final int KEY_ESCAPE = 256;
    public static final int KEY_ENTER = 257;
    public static final int KEY_TAB = 258;
    public static final int KEY_BACKSPACE = 259;
    public static final int KEY_DELETE = 261;
    public static final int KEY_RIGHT = 262;
    public static final int KEY_LEFT = 263;
    public static final int KEY_DOWN = 264;
    public static final int KEY_UP = 265;
    public static final int KEY_PAGE_DOWN = 267;
    public static final int KEY_PAGE_UP = 266;
    public static final int KEY_HOME = 268;
    public static final int KEY_END = 269;
    public static final int KEY_KP_ENTER = 335;

    public static final int MOD_SHIFT = 1;
    public static final int MOD_CTRL = 2;
    public static final int MOD_ALT = 4;
    public static final int MOD_SUPER = 8;

    // ---- Power commands for sys_power ----
    public static final int POWER_SHUTDOWN = 0;
    public static final int POWER_REBOOT = 1;

    private HostAbi() {
    }
}
