package com.example.wasmtest.computer;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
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
    private final AtomicBoolean interruptPending = new AtomicBoolean(false);
    private RunGuard rootGuard;

    public ExecutionSession() {
        this(HostAbi.CPU_SPIN_LIMIT_MS, null);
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
        if (command != HostAbi.POWER_SHUTDOWN && command != HostAbi.POWER_REBOOT) {
            return HostAbi.EINVAL;
        }
        if (powerCallback == null) {
            return HostAbi.ENOSYS;
        }
        powerCallback.accept(command);
        return 0;
    }

    void registerProcess(RunGuard guard, Thread thread) {
        threads.put(guard, thread);
        synchronized (processLock) {
            if (guard.parent() == null) {
                rootGuard = guard;
                interruptPending.set(false);
            }
        }
    }

    void unregisterProcess(RunGuard guard) {
        threads.remove(guard);
        synchronized (processLock) {
            if (rootGuard == guard) {
                rootGuard = null;
                interruptPending.set(false);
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
            interruptPending.set(true);
            events.wake();
            return false;
        }
        return false;
    }

    /**
     * Consumes a pending top-level interrupt. Used by {@code ev_pull} so the interrupt is
     * delivered as {@code EV_INTERRUPT} ahead of queued input and cannot be evicted by FIFO
     * overflow.
     */
    public boolean consumeInterrupt() {
        return interruptPending.getAndSet(false);
    }

    public boolean hasPendingInterrupt() {
        return interruptPending.get();
    }

    /**
     * Emergency escape hatch for the whole computer (for example a future UI button or a
     * double Ctrl+C): cancels the root process tree instead of only queueing an event.
     */
    public boolean forceStop() {
        RunGuard root;
        synchronized (processLock) {
            root = rootGuard;
        }
        if (root == null || !root.isActive()) {
            return false;
        }
        root.cancel();
        Thread thread = threads.get(root);
        if (thread != null) {
            thread.interrupt();
        }
        return true;
    }

    @Override
    public void close() {
        interruptPending.set(false);
        watchdog.close();
    }
}
