package com.example.wasmtest.computer;

import org.junit.jupiter.api.Test;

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

            assertEquals(0, session.requestPower(AbiV2.POWER_REBOOT));
            assertEquals(AbiV2.POWER_REBOOT, powerCommand.get());
            assertEquals(0, session.requestPower(AbiV2.POWER_SHUTDOWN));
            assertEquals(AbiV2.POWER_SHUTDOWN, powerCommand.get());
            assertEquals(AbiV2.EINVAL, session.requestPower(2));
        }
        try (ExecutionSession noPower = new ExecutionSession()) {
            assertEquals(AbiV2.ENOSYS, noPower.requestPower(AbiV2.POWER_SHUTDOWN));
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

            assertFalse(session.interrupt(), "with no active child an event is queued for root");
            assertEquals(1, session.events().size());
            EventQueue.Event event = session.events().peek();
            assertEquals(AbiV2.EV_INTERRUPT, event.type());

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
        }
    }
}
