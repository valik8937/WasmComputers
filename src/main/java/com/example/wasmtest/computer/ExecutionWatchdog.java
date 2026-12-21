package com.example.wasmtest.computer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Per-process CPU spin watchdog. Each registered {@link RunGuard} has its own accumulated
 * active time; blocking host calls (sleep, blocking event pull, waiting for a child
 * process) pause and later resume the timer. When a process accumulates the configured
 * limit it is cancelled with {@link RunGuard.CancelReason#TIMED_OUT} and its worker
 * thread is interrupted so pure guest loops stop as well.
 */
public final class ExecutionWatchdog implements AutoCloseable {
    private static final long TICK_MILLIS = 10L;
    private static final ScheduledExecutorService SCHEDULER = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "wasm-computer-watchdog");
        thread.setDaemon(true);
        return thread;
    });

    private static final class State {
        final Thread thread;
        long activeSinceNanos;
        long accumulatedNanos;
        long pausedSinceNanos;
        boolean paused;

        State(Thread thread, long nowNanos) {
            this.thread = thread;
            this.activeSinceNanos = nowNanos;
        }
    }

    private final long limitMs;
    private final Object lock = new Object();
    private final Map<RunGuard, State> states = new HashMap<>();
    private final ScheduledFuture<?> task;

    public ExecutionWatchdog(long limitMs) {
        if (limitMs <= 0) {
            throw new IllegalArgumentException("limitMs must be positive");
        }
        this.limitMs = limitMs;
        this.task = SCHEDULER.scheduleAtFixedRate(this::tick, TICK_MILLIS, TICK_MILLIS, TimeUnit.MILLISECONDS);
    }

    public long limitMs() {
        return limitMs;
    }

    public void register(RunGuard guard, Thread thread) {
        synchronized (lock) {
            states.put(guard, new State(thread, System.nanoTime()));
        }
    }

    public void unregister(RunGuard guard) {
        synchronized (lock) {
            states.remove(guard);
        }
    }

    /**
     * Pauses the process CPU timer while it is blocked in a cooperative host call
     * ({@code ev_pull(timeout != 0)}, {@code sleep_ms(ms > 0)}, child {@code sys_exec}).
     * The accumulated active time is kept while paused; on {@link #resume} the blocked
     * duration is subtracted from it (leaky bucket), so a short {@code sleep_ms(1)} cannot
     * reset a near-exhausted spin budget.
     */
    public void pause(RunGuard guard) {
        synchronized (lock) {
            State state = states.get(guard);
            if (state == null || state.paused) {
                return;
            }
            long now = System.nanoTime();
            state.accumulatedNanos += Math.max(0L, now - state.activeSinceNanos);
            state.paused = true;
            state.pausedSinceNanos = now;
        }
    }

    /**
     * Resumes the process CPU timer after a blocking host call returns. The time spent blocked
     * drains the accumulated budget one-for-one (clamped at zero).
     */
    public void resume(RunGuard guard) {
        synchronized (lock) {
            State state = states.get(guard);
            if (state == null || !state.paused) {
                return;
            }
            long now = System.nanoTime();
            long blockedNanos = Math.max(0L, now - state.pausedSinceNanos);
            state.accumulatedNanos = Math.max(0L, state.accumulatedNanos - blockedNanos);
            state.activeSinceNanos = now;
            state.paused = false;
        }
    }

    /**
     * Resumes the process CPU timer without draining the accumulated budget. Used while a
     * parent waits for a child {@code sys_exec}: blocking time is not charged, but spawning a
     * child cannot be used to wipe the parent's remaining spin budget.
     */
    public void resumeKeepingBudget(RunGuard guard) {
        synchronized (lock) {
            State state = states.get(guard);
            if (state == null || !state.paused) {
                return;
            }
            state.activeSinceNanos = System.nanoTime();
            state.paused = false;
        }
    }

    public boolean isPaused(RunGuard guard) {
        synchronized (lock) {
            State state = states.get(guard);
            return state != null && state.paused;
        }
    }

    public boolean isRegistered(RunGuard guard) {
        synchronized (lock) {
            return states.containsKey(guard);
        }
    }

    private void tick() {
        List<Map.Entry<RunGuard, State>> expired = new ArrayList<>();
        synchronized (lock) {
            if (states.isEmpty()) {
                return;
            }
            long now = System.nanoTime();
            long limitNanos = TimeUnit.MILLISECONDS.toNanos(limitMs);
            for (Map.Entry<RunGuard, State> entry : states.entrySet()) {
                RunGuard guard = entry.getKey();
                State state = entry.getValue();
                if (state.paused || !guard.isActive()) {
                    continue;
                }
                long elapsed = state.accumulatedNanos + Math.max(0L, now - state.activeSinceNanos);
                if (elapsed >= limitNanos) {
                    state.accumulatedNanos = elapsed;
                    state.paused = true;
                    state.pausedSinceNanos = now;
                    expired.add(entry);
                }
            }
        }
        // Call into RunGuard outside the watchdog lock to avoid lock-order inversions with
        // guest threads that hold a guard monitor while touching the watchdog.
        for (Map.Entry<RunGuard, State> entry : expired) {
            entry.getKey().timeout();
            entry.getValue().thread.interrupt();
        }
    }

    @Override
    public void close() {
        task.cancel(false);
        synchronized (lock) {
            states.clear();
        }
    }
}
