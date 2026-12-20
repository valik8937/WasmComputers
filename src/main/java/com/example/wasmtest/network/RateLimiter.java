package com.example.wasmtest.network;

/** Simple token-bucket rate limiter for client-to-server terminal packets. */
public final class RateLimiter {
    private final double capacity;
    private final double refillPerSecond;
    private double tokens;
    private long lastRefillNanos;

    public RateLimiter(int capacity, double refillPerSecond) {
        if (capacity <= 0 || refillPerSecond <= 0) {
            throw new IllegalArgumentException("Rate limiter capacity and refill must be positive");
        }
        this.capacity = capacity;
        this.refillPerSecond = refillPerSecond;
        this.tokens = capacity;
        this.lastRefillNanos = System.nanoTime();
    }

    public synchronized boolean tryAcquire() {
        return tryAcquire(1, System.nanoTime());
    }

    public synchronized boolean tryAcquire(int permits, long nowNanos) {
        if (permits <= 0) {
            return true;
        }
        if (nowNanos > lastRefillNanos) {
            double elapsedSeconds = (nowNanos - lastRefillNanos) / 1_000_000_000.0D;
            tokens = Math.min(capacity, tokens + elapsedSeconds * refillPerSecond);
            lastRefillNanos = nowNanos;
        }
        if (tokens < permits) {
            return false;
        }
        tokens -= permits;
        return true;
    }
}
