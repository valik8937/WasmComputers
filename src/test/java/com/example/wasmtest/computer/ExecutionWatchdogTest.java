package com.example.wasmtest.computer;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for the per-process CPU spin watchdog. */
class ExecutionWatchdogTest {
    @Test
    void timesOutContinuousCpuSpin() throws Exception {
        try (ExecutionWatchdog watchdog = new ExecutionWatchdog(100)) {
            RunGuard guard = new RunGuard();
            CountDownLatch interrupted = new CountDownLatch(1);
            Thread worker = new Thread(() -> {
                watchdog.register(guard, Thread.currentThread());
                try {
                    while (!Thread.currentThread().isInterrupted()) {
                        Thread.onSpinWait();
                    }
                } finally {
                    watchdog.unregister(guard);
                    interrupted.countDown();
                }
            }, "watchdog-timeout-test");
            worker.setDaemon(true);
            worker.start();
            assertTrue(interrupted.await(3, TimeUnit.SECONDS),
                    "watchdog did not stop the spinning process");
            assertEquals(RunGuard.CancelReason.TIMED_OUT, guard.cancelReason());
            assertFalse(guard.isActive());
            worker.join(1000L);
        }
    }

    @Test
    void shortPauseDoesNotResetTheSpinBudget() throws Exception {
        try (ExecutionWatchdog watchdog = new ExecutionWatchdog(200)) {
            RunGuard guard = new RunGuard();
            CountDownLatch done = new CountDownLatch(1);
            AtomicBoolean interrupted = new AtomicBoolean(false);
            Thread worker = new Thread(() -> {
                watchdog.register(guard, Thread.currentThread());
                try {
                    // Charge ~100 ms, pause for only 1 ms, then keep burning CPU.
                    Thread.sleep(100L);
                    watchdog.pause(guard);
                    Thread.sleep(1L);
                    watchdog.resume(guard);
                    Thread.sleep(300L);
                } catch (InterruptedException e) {
                    interrupted.set(true);
                } finally {
                    watchdog.unregister(guard);
                    done.countDown();
                }
            }, "watchdog-short-pause-test");
            worker.setDaemon(true);
            worker.start();
            assertTrue(done.await(3, TimeUnit.SECONDS), "watchdog test thread did not finish");
            assertTrue(interrupted.get(), "a 1 ms pause must not wipe the 200 ms spin budget");
            assertEquals(RunGuard.CancelReason.TIMED_OUT, guard.cancelReason());
            assertFalse(guard.isActive());
        }
    }

    @Test
    void longPauseDrainsAccumulatedBudget() throws Exception {
        try (ExecutionWatchdog watchdog = new ExecutionWatchdog(200)) {
            RunGuard guard = new RunGuard();
            CountDownLatch done = new CountDownLatch(1);
            AtomicBoolean interrupted = new AtomicBoolean(false);
            Thread worker = new Thread(() -> {
                watchdog.register(guard, Thread.currentThread());
                try {
                    // Charge ~100 ms, then block for much longer than the limit.
                    Thread.sleep(100L);
                    watchdog.pause(guard);
                    Thread.sleep(350L);
                    watchdog.resume(guard);
                    // The blocked time drained the bucket, so 100 ms more is still safe.
                    Thread.sleep(100L);
                } catch (InterruptedException e) {
                    interrupted.set(true);
                } finally {
                    watchdog.unregister(guard);
                    done.countDown();
                }
            }, "watchdog-long-pause-test");
            worker.setDaemon(true);
            worker.start();
            assertTrue(done.await(3, TimeUnit.SECONDS), "watchdog test thread did not finish");
            assertFalse(interrupted.get(), "time spent blocked must drain the spin budget");
            assertTrue(guard.isActive());
        }
    }

    @Test
    void resumeKeepingBudgetPreservesAccumulatedTime() throws Exception {
        try (ExecutionWatchdog watchdog = new ExecutionWatchdog(200)) {
            RunGuard guard = new RunGuard();
            CountDownLatch done = new CountDownLatch(1);
            AtomicBoolean interrupted = new AtomicBoolean(false);
            Thread worker = new Thread(() -> {
                watchdog.register(guard, Thread.currentThread());
                try {
                    // Charge ~100 ms, then wait for a "child" for 300 ms without draining.
                    Thread.sleep(100L);
                    watchdog.pause(guard);
                    Thread.sleep(300L);
                    watchdog.resumeKeepingBudget(guard);
                    // The old ~100 ms plus this 150 ms must exceed the 200 ms limit.
                    Thread.sleep(150L);
                } catch (InterruptedException e) {
                    interrupted.set(true);
                } finally {
                    watchdog.unregister(guard);
                    done.countDown();
                }
            }, "watchdog-keep-budget-test");
            worker.setDaemon(true);
            worker.start();
            assertTrue(done.await(3, TimeUnit.SECONDS), "watchdog test thread did not finish");
            assertTrue(interrupted.get(), "waiting for a child must not reset the parent budget");
            assertEquals(RunGuard.CancelReason.TIMED_OUT, guard.cancelReason());
        }
    }

    @Test
    void pausingOneProcessDoesNotPauseAnother() throws Exception {
        try (ExecutionWatchdog watchdog = new ExecutionWatchdog(150)) {
            RunGuard pausedGuard = new RunGuard();
            RunGuard activeGuard = new RunGuard();
            CountDownLatch activeTimedOut = new CountDownLatch(1);
            Thread pausedThread = new Thread(() -> {
            }, "paused-process");
            Thread activeThread = new Thread(() -> {
                watchdog.register(activeGuard, Thread.currentThread());
                try {
                    while (!Thread.currentThread().isInterrupted()) {
                        Thread.onSpinWait();
                    }
                } finally {
                    watchdog.unregister(activeGuard);
                    activeTimedOut.countDown();
                }
            }, "active-process");
            activeThread.setDaemon(true);
            watchdog.register(pausedGuard, pausedThread);
            watchdog.pause(pausedGuard);
            activeThread.start();
            assertTrue(activeTimedOut.await(3, TimeUnit.SECONDS));
            assertEquals(RunGuard.CancelReason.TIMED_OUT, activeGuard.cancelReason());
            assertEquals(RunGuard.CancelReason.NONE, pausedGuard.cancelReason());
            watchdog.unregister(pausedGuard);
        }
    }
}
