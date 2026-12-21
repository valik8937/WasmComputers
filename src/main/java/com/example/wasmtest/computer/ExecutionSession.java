package com.example.wasmtest.computer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntConsumer;

/**
 * Long-lived state of one powered computer session: raw event queue, monotonic clock,
 * watchdog, power request callback and the currently running process tree.
 */
public final class ExecutionSession implements AutoCloseable {
    private final EventQueue events = new EventQueue();
    private final ExecutionWatchdog watchdog;
    private final long originNanos = System.nanoTime();
    private final IntConsumer powerCallback;
    private final Map<RunGuard, Thread> threads = new ConcurrentHashMap<>();
    private final Object processLock = new Object();
    private RunGuard rootGuard;

    public ExecutionSession() {
        this(AbiV2.CPU_SPIN_LIMIT_MS, null);
    }

    public ExecutionSession(long spinLimitMs, IntConsumer powerCallback) {
        this.watchdog = new ExecutionWatchdog(spinLimitMs);
        this.powerCallback = powerCallback;
    }

    public EventQueue events() {
        return events;
    }

    public ExecutionWatchdog watchdog() {
        return watchdog;
    }

    /** Monotonic milliseconds since this session was created. Never decreases. */
    public long clockMonoMs() {
        return Math.max(0L, (System.nanoTime() - originNanos) / 1_000_000L);
    }

    /** Requests a power action ({@code 0=shutdown}, {@code 1=reboot}). */
    public int requestPower(int command) {
        if (command != AbiV2.POWER_SHUTDOWN && command != AbiV2.POWER_REBOOT) {
            return AbiV2.EINVAL;
        }
        if (powerCallback == null) {
            return AbiV2.ENOSYS;
        }
        powerCallback.accept(command);
        return 0;
    }

    void registerProcess(RunGuard guard, Thread thread) {
        threads.put(guard, thread);
        synchronized (processLock) {
            if (guard.parent() == null) {
                rootGuard = guard;
            }
        }
    }

    void unregisterProcess(RunGuard guard) {
        threads.remove(guard);
        synchronized (processLock) {
            if (rootGuard == guard) {
                rootGuard = null;
            }
        }
    }

    Thread threadOf(RunGuard guard) {
        return threads.get(guard);
    }

    /**
     * Interrupts the deepest active child process, or queues an {@code EV_INTERRUPT}
     * event for the top-level process when no child is running.
     *
     * @return {@code true} when a child process was cancelled, {@code false} when an
     *         interrupt event was queued instead
     */
    public boolean interrupt() {
        RunGuard root;
        synchronized (processLock) {
            root = rootGuard;
        }
        if (root != null && root.isActive()) {
            RunGuard current = root;
            while (true) {
                RunGuard child = current.activeChild();
                if (child == null || !child.isActive()) {
                    break;
                }
                current = child;
            }
            if (current != root) {
                current.interrupt();
                Thread thread = threads.get(current);
                if (thread != null) {
                    thread.interrupt();
                }
                return true;
            }
            events.pushInterrupt();
            return false;
        }
        return false;
    }

    @Override
    public void close() {
        watchdog.close();
    }
}
