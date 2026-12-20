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
 */
public final class RunGuard {
    /** Thrown when guest code tries to call a host function after its run was cancelled. */
    public static final class CancelledException extends RuntimeException {
        public CancelledException() {
            super("Execution cancelled");
        }
    }

    private final Object monitor = new Object();
    private final int generation;
    private final IntSupplier currentGeneration;
    private boolean active = true;

    public RunGuard() {
        this(-1, null);
    }

    public RunGuard(int generation, IntSupplier currentGeneration) {
        this.generation = generation;
        this.currentGeneration = currentGeneration;
    }

    private boolean isActiveLocked() {
        if (!active) {
            return false;
        }
        return currentGeneration == null || generation < 0 || currentGeneration.getAsInt() == generation;
    }

    public boolean isActive() {
        synchronized (monitor) {
            return isActiveLocked();
        }
    }

    /** Deactivates the guard and waits for any host call currently holding it to finish. */
    public boolean cancel() {
        synchronized (monitor) {
            boolean wasActive = active;
            active = false;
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
