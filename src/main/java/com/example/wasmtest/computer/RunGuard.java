package com.example.wasmtest.computer;

import java.util.function.IntSupplier;
import java.util.function.Supplier;

/**
 * Thread-safe cancellation gate shared between a running program and the server thread
 * that owns the computer.
 *
 * <p>Every host filesystem import and terminal output executes while holding this gate's
 * monitor. Cancelling the run takes the same monitor, so once {@link #cancel()} returns no
 * in-flight or future host call from the old run can mutate the shared filesystem or
 * terminal. An optional generation supplier rejects host calls as soon as the owning
 * computer's run generation advances (reboot, power off, or a newer launch).</p>
 *
 * <p>Nested {@code sys_exec} children get a child guard via {@link #newChild()}: the child
 * is inactive whenever its parent is inactive (root cancellation still tears down the
 * whole tree), while cancelling or interrupting only the child leaves the parent running.
 * </p>
 */
public final class RunGuard {
    /** Why a guard became inactive. */
    public enum CancelReason {
        NONE,
        CANCELLED,
        INTERRUPTED,
        TIMED_OUT
    }

    /** Thrown when guest code tries to call a host function after its run was cancelled. */
    public static final class CancelledException extends RuntimeException {
        public CancelledException() {
            super("Execution cancelled");
        }
    }

    private final Object monitor = new Object();
    private final int generation;
    private final IntSupplier currentGeneration;
    private final RunGuard parent;
    private volatile boolean active = true;
    private volatile CancelReason reason = CancelReason.NONE;
    private volatile RunGuard activeChild;

    public RunGuard() {
        this(-1, null, null);
    }

    public RunGuard(int generation, IntSupplier currentGeneration) {
        this(generation, currentGeneration, null);
    }

    private RunGuard(int generation, IntSupplier currentGeneration, RunGuard parent) {
        this.generation = generation;
        this.currentGeneration = currentGeneration;
        this.parent = parent;
    }

    /** Creates a child process guard sharing the parent's generation and cancellation chain. */
    public RunGuard newChild() {
        return new RunGuard(generation, currentGeneration, this);
    }

    public RunGuard parent() {
        return parent;
    }

    public RunGuard activeChild() {
        return activeChild;
    }

    public void setActiveChild(RunGuard child) {
        this.activeChild = child;
    }

    public void clearActiveChild(RunGuard child) {
        if (this.activeChild == child) {
            this.activeChild = null;
        }
    }

    private boolean isActiveLocked() {
        if (!active) {
            return false;
        }
        if (currentGeneration != null && generation >= 0
                && currentGeneration.getAsInt() != generation) {
            return false;
        }
        RunGuard ancestor = parent;
        return ancestor == null || ancestor.isActive();
    }

    public boolean isActive() {
        return isActiveLocked();
    }

    public CancelReason cancelReason() {
        return reason;
    }

    /** Deactivates the guard and waits for any host call currently holding it to finish. */
    public boolean cancel() {
        synchronized (monitor) {
            boolean wasActive = active;
            active = false;
            if (reason == CancelReason.NONE) {
                reason = CancelReason.CANCELLED;
            }
            return wasActive;
        }
    }

    /** Cancels only this process with an interrupt reason (Ctrl+C for a child). */
    public boolean interrupt() {
        synchronized (monitor) {
            boolean wasActive = active;
            active = false;
            reason = CancelReason.INTERRUPTED;
            return wasActive;
        }
    }

    /** Cancels this process because the CPU spin watchdog fired. */
    public boolean timeout() {
        synchronized (monitor) {
            boolean wasActive = active;
            active = false;
            reason = CancelReason.TIMED_OUT;
            return wasActive;
        }
    }

    /** Runs a host action only while active; throws {@link CancelledException} afterwards. */
    public <T> T call(Supplier<T> action) {
        synchronized (monitor) {
            if (!isActiveLocked()) {
                throw new CancelledException();
            }
            return action.get();
        }
    }

    /** Runs a host action only while active; throws {@link CancelledException} afterwards. */
    public void run(Runnable action) {
        synchronized (monitor) {
            if (!isActiveLocked()) {
                throw new CancelledException();
            }
            action.run();
        }
    }

    /** Checks that the run is still active, throwing {@link CancelledException} if not. */
    public void requireActive() {
        synchronized (monitor) {
            if (!isActiveLocked()) {
                throw new CancelledException();
            }
        }
    }
}
