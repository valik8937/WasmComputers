package com.example.wasmtest;

/**
 * Pure-Java server resource limits shared by the Forge config, hardware code and unit
 * tests. Kept in a Minecraft-free class so unit tests can change and read limits without
 * bootstrapping Forge's config system.
 */
public final class ServerLimits {
    public static final int DEFAULT_MAX_RAM_MIB = 64;
    public static final int DEFAULT_MAX_DISK_SIZE_MIB = 64;
    public static final int MAX_RAM_LIMIT_MIB = 256;
    public static final int MAX_DISK_LIMIT_MIB = 256;

    // Future internet card safety bounds (the card itself is not implemented yet).
    public static final boolean DEFAULT_INTERNET_CARD_ENABLED = false;
    public static final long DEFAULT_HTTP_MAX_RESPONSE_BODY_BYTES = 1024L * 1024L;
    public static final long MIN_HTTP_MAX_RESPONSE_BODY_BYTES = 1024L;
    public static final long MAX_HTTP_MAX_RESPONSE_BODY_BYTES = 16L * 1024L * 1024L;
    public static final long DEFAULT_HTTP_TIMEOUT_MILLIS = 10_000L;
    public static final long MIN_HTTP_TIMEOUT_MILLIS = 100L;
    public static final long MAX_HTTP_TIMEOUT_MILLIS = 120_000L;
    public static final int DEFAULT_HTTP_RATE_PER_MINUTE = 60;
    public static final int MIN_HTTP_RATE_PER_MINUTE = 1;
    public static final int MAX_HTTP_RATE_PER_MINUTE = 10_000;

    private static volatile int maxRam = DEFAULT_MAX_RAM_MIB;
    private static volatile int maxDiskSize = DEFAULT_MAX_DISK_SIZE_MIB;
    private static volatile boolean internetCardEnabled = DEFAULT_INTERNET_CARD_ENABLED;
    private static volatile long httpMaxResponseBodyBytes = DEFAULT_HTTP_MAX_RESPONSE_BODY_BYTES;
    private static volatile long httpTimeoutMillis = DEFAULT_HTTP_TIMEOUT_MILLIS;
    private static volatile int httpRatePerMinute = DEFAULT_HTTP_RATE_PER_MINUTE;

    private ServerLimits() {
    }

    public static int maxRamMiB() {
        return maxRam;
    }

    public static int maxDiskSizeMiB() {
        return maxDiskSize;
    }

    public static long maxRamBytes() {
        return (long) Math.max(1, maxRam) * 1024L * 1024L;
    }

    public static long maxDiskSizeBytes() {
        return (long) Math.max(1, maxDiskSize) * 1024L * 1024L;
    }

    /** Called by the Forge config load/reload handler with the configured MiB values. */
    public static void apply(int maxRamMiB, int maxDiskSizeMiB) {
        maxRam = clamp(maxRamMiB, 1, MAX_RAM_LIMIT_MIB);
        maxDiskSize = clamp(maxDiskSizeMiB, 1, MAX_DISK_LIMIT_MIB);
    }

    /** Whether computers may use the (future) internet card at all. Default {@code false}. */
    public static boolean internetCardEnabled() {
        return internetCardEnabled;
    }

    public static void setInternetCardEnabled(boolean enabled) {
        internetCardEnabled = enabled;
    }

    /** Maximum HTTP response body (bytes) an internet card may download. */
    public static long httpMaxResponseBodyBytes() {
        return httpMaxResponseBodyBytes;
    }

    /** HTTP connect/read timeout budget in milliseconds. */
    public static long httpTimeoutMillis() {
        return httpTimeoutMillis;
    }

    /** Maximum HTTP requests per minute per computer. */
    public static int httpRatePerMinute() {
        return httpRatePerMinute;
    }

    /**
     * Called by the Forge config load/reload handler; values are clamped to safe ranges.
     */
    public static void setHttpLimits(long maxResponseBodyBytes, long timeoutMillis, int ratePerMinute) {
        httpMaxResponseBodyBytes = clampLong(maxResponseBodyBytes,
                MIN_HTTP_MAX_RESPONSE_BODY_BYTES, MAX_HTTP_MAX_RESPONSE_BODY_BYTES);
        httpTimeoutMillis = clampLong(timeoutMillis, MIN_HTTP_TIMEOUT_MILLIS, MAX_HTTP_TIMEOUT_MILLIS);
        httpRatePerMinute = clamp(ratePerMinute, MIN_HTTP_RATE_PER_MINUTE, MAX_HTTP_RATE_PER_MINUTE);
    }

    /** Visible for tests: resets both limits to their defaults. */
    public static void resetToDefaults() {
        apply(DEFAULT_MAX_RAM_MIB, DEFAULT_MAX_DISK_SIZE_MIB);
        internetCardEnabled = DEFAULT_INTERNET_CARD_ENABLED;
        setHttpLimits(DEFAULT_HTTP_MAX_RESPONSE_BODY_BYTES, DEFAULT_HTTP_TIMEOUT_MILLIS,
                DEFAULT_HTTP_RATE_PER_MINUTE);
    }

    public static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    public static long clampLong(long value, long min, long max) {
        return Math.max(min, Math.min(max, value));
    }
}
