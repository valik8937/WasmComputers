package com.example.wasmtest.computer;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for the long-lived execution session (clock, power, process tree, interrupts). */
class ExecutionSessionTest {
    @Test
    void clockIsMonotonicAndPowerCallbackReceivesCommands() throws Exception {
        AtomicInteger powerCommand = new AtomicInteger(-1);
        try (ExecutionSession session = new ExecutionSession(5000, powerCommand::set)) {
            long first = session.clockMonoMs();
            Thread.sleep(20L);
            long second = session.clockMonoMs();
            assertTrue(first >= 0);
            assertTrue(second >= first, first + " -> " + second);

            assertEquals(0, session.requestPower(HostAbi.POWER_REBOOT));
            assertEquals(HostAbi.POWER_REBOOT, powerCommand.get());
            assertEquals(0, session.requestPower(HostAbi.POWER_SHUTDOWN));
            assertEquals(HostAbi.POWER_SHUTDOWN, powerCommand.get());
            assertEquals(HostAbi.EINVAL, session.requestPower(2));
        }
        try (ExecutionSession noPower = new ExecutionSession()) {
            assertEquals(HostAbi.ENOSYS, noPower.requestPower(HostAbi.POWER_SHUTDOWN));
        }
    }

    @Test
    void interruptTargetsDeepestChildAndThenQueuesEventForRoot() {
        try (ExecutionSession session = new ExecutionSession(5000, null)) {
            RunGuard root = new RunGuard();
            RunGuard child = root.newChild();
            RunGuard grandchild = child.newChild();
            Thread dummy = new Thread(() -> {
            }, "session-dummy");
            session.registerProcess(root, dummy);
            session.registerProcess(child, dummy);
            session.registerProcess(grandchild, dummy);
            root.setActiveChild(child);
            child.setActiveChild(grandchild);

            assertTrue(session.interrupt(), "deepest child must be interrupted first");
            assertEquals(RunGuard.CancelReason.INTERRUPTED, grandchild.cancelReason());
            assertTrue(root.isActive());
            assertTrue(child.isActive());

            assertTrue(session.interrupt(), "then the child");
            assertEquals(RunGuard.CancelReason.INTERRUPTED, child.cancelReason());
            assertTrue(root.isActive());

            assertFalse(session.interrupt(), "with no active child an interrupt flag is set for root");
            assertTrue(session.hasPendingInterrupt());
            assertTrue(session.consumeInterrupt());
            assertFalse(session.hasPendingInterrupt());

            session.unregisterProcess(grandchild);
            session.unregisterProcess(child);
            session.unregisterProcess(root);
        }
    }

    @Test
    void interruptWithoutActiveProcessDoesNotQueueStaleEvent() {
        try (ExecutionSession session = new ExecutionSession(5000, null)) {
            assertFalse(session.interrupt());
            assertEquals(0, session.events().size());
            assertFalse(session.hasPendingInterrupt());
        }
    }

    @Test
    void pendingInterruptSurvivesQueueOverflowAndPreemptsQueuedEvents() {
        try (ExecutionSession session = new ExecutionSession(5000, null)) {
            RunGuard root = new RunGuard();
            session.registerProcess(root, new Thread(() -> {
            }, "session-dummy"));
            for (int i = 0; i < 2000; i++) {
                session.events().pushChar('x');
            }
            assertEquals(1024, session.events().size(), "queue must stay bounded");

            assertFalse(session.interrupt());
            assertTrue(session.hasPendingInterrupt(),
                    "the interrupt flag must live outside the evictable FIFO");

            EventQueue.Pull pull = session.events().pull(0, 64, root, session::consumeInterrupt);
            assertEquals(EventQueue.PULL_EVENT, pull.status());
            ByteBuffer event = ByteBuffer.wrap(pull.data()).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(HostAbi.EV_INTERRUPT, event.getInt());
            assertEquals(0, event.getInt());
            assertEquals(8, pull.data().length);
            assertEquals(1024, session.events().size(), "queued input must remain intact");
            assertFalse(session.hasPendingInterrupt());

            session.unregisterProcess(root);
        }
    }

    @Test
    void forceStopCancelsTheRootProcess() {
        try (ExecutionSession session = new ExecutionSession(5000, null)) {
            RunGuard root = new RunGuard();
            session.registerProcess(root, new Thread(() -> {
            }, "session-dummy"));
            assertTrue(session.forceStop());
            assertEquals(RunGuard.CancelReason.CANCELLED, root.cancelReason());
            assertFalse(root.isActive());
            session.unregisterProcess(root);
        }
    }
}
