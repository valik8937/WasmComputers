package com.example.wasmtest.computer;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for the bounded raw event queue and its wire format. */
class EventQueueTest {
    private static ByteBuffer event(EventQueue queue, int cap) {
        EventQueue.Pull pull = queue.pull(0, cap, new RunGuard());
        assertEquals(EventQueue.PULL_EVENT, pull.status());
        assertNotNull(pull.data());
        return ByteBuffer.wrap(pull.data()).order(ByteOrder.LITTLE_ENDIAN);
    }

    @Test
    void encodesEveryRawEventType() {
        EventQueue queue = new EventQueue(16);
        queue.pushKeyDown(65, 30, 2);
        queue.pushChar('A');
        queue.pushPaste("привіт");
        queue.pushScroll(-1);
        queue.pushResize(80, 25);
        queue.pushInterrupt();

        ByteBuffer key = event(queue, 64);
        assertEquals(HostAbi.EV_KEY_DOWN, key.getInt());
        assertEquals(12, key.getInt());
        assertEquals(65, key.getInt());
        assertEquals(30, key.getInt());
        assertEquals(2, key.getInt());

        ByteBuffer ch = event(queue, 64);
        assertEquals(HostAbi.EV_CHAR, ch.getInt());
        assertEquals(4, ch.getInt());
        assertEquals('A', ch.getInt());

        ByteBuffer paste = event(queue, 64);
        assertEquals(HostAbi.EV_PASTE, paste.getInt());
        assertEquals("привіт".getBytes(StandardCharsets.UTF_8).length, paste.getInt());

        ByteBuffer scroll = event(queue, 64);
        assertEquals(HostAbi.EV_SCROLL, scroll.getInt());
        assertEquals(4, scroll.getInt());
        assertEquals(-1, scroll.getInt());

        ByteBuffer resize = event(queue, 64);
        assertEquals(HostAbi.EV_RESIZE, resize.getInt());
        assertEquals(8, resize.getInt());
        assertEquals(80, resize.getInt());
        assertEquals(25, resize.getInt());

        ByteBuffer interrupt = event(queue, 64);
        assertEquals(HostAbi.EV_INTERRUPT, interrupt.getInt());
        assertEquals(0, interrupt.getInt());
    }

    @Test
    void padsPayloadToFourByteBoundaryWithZeros() {
        EventQueue queue = new EventQueue(4);
        queue.pushPaste("abcde");
        EventQueue.Pull pull = queue.pull(0, 32, new RunGuard());
        assertEquals(EventQueue.PULL_EVENT, pull.status());
        assertEquals(16, pull.data().length, "8-byte header + 5 bytes + 3 padding");
        ByteBuffer buffer = ByteBuffer.wrap(pull.data()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(HostAbi.EV_PASTE, buffer.getInt());
        assertEquals(5, buffer.getInt());
        assertEquals("abcde", new String(pull.data(), 8, 5, StandardCharsets.UTF_8));
        assertEquals(0, pull.data()[13]);
        assertEquals(0, pull.data()[14]);
        assertEquals(0, pull.data()[15]);
    }

    @Test
    void longPasteIsSplitOnUtf8Boundaries() {
        EventQueue queue = new EventQueue(4);
        queue.pushPaste("a".repeat(5000));
        EventQueue.Pull first = queue.pull(0, HostAbi.MAX_EVENT_BYTES, new RunGuard());
        assertEquals(EventQueue.PULL_EVENT, first.status());
        assertEquals(HostAbi.MAX_EVENT_PASTE_BYTES, payloadLength(first.data()));
        EventQueue.Pull second = queue.pull(0, HostAbi.MAX_EVENT_BYTES, new RunGuard());
        assertEquals(EventQueue.PULL_EVENT, second.status());
        assertEquals(5000 - HostAbi.MAX_EVENT_PASTE_BYTES, payloadLength(second.data()));
        assertEquals(0, queue.size());

        // Multi-byte characters are never split across EV_PASTE events.
        EventQueue multibyte = new EventQueue(8);
        String text = "ї".repeat(3000);
        multibyte.pushPaste(text);
        StringBuilder reassembled = new StringBuilder();
        int events = 0;
        while (multibyte.size() > 0) {
            EventQueue.Pull pull = multibyte.pull(0, HostAbi.MAX_EVENT_BYTES, new RunGuard());
            assertEquals(EventQueue.PULL_EVENT, pull.status());
            assertEquals(HostAbi.EV_PASTE, ByteBuffer.wrap(pull.data()).order(ByteOrder.LITTLE_ENDIAN).getInt());
            int payloadLength = payloadLength(pull.data());
            assertTrue(payloadLength <= HostAbi.MAX_EVENT_PASTE_BYTES);
            reassembled.append(new String(pull.data(), 8, payloadLength, StandardCharsets.UTF_8));
            events++;
        }
        assertEquals(2, events, "6000 UTF-8 bytes must split into two events");
        assertEquals(text, reassembled.toString());
    }

    private static int payloadLength(byte[] encodedEvent) {
        return ByteBuffer.wrap(encodedEvent).order(ByteOrder.LITTLE_ENDIAN).getInt(4);
    }

    @Test
    void timeoutAndSmallBufferKeepEventQueued() {
        EventQueue queue = new EventQueue(4);
        EventQueue.Pull timeout = queue.pull(1, 64, new RunGuard());
        assertEquals(EventQueue.PULL_TIMEOUT, timeout.status());
        assertEquals(0, queue.size());

        queue.pushChar('Z');
        EventQueue.Pull tooSmall = queue.pull(0, 8, new RunGuard());
        assertEquals(HostAbi.ERANGE, tooSmall.status());
        assertEquals(1, queue.size(), "the event must remain queued when the buffer is too small");

        EventQueue.Pull retried = queue.pull(0, 64, new RunGuard());
        assertEquals(EventQueue.PULL_EVENT, retried.status());
        assertEquals(0, queue.size());
    }

    @Test
    void fullQueueDropsOldestEvent() {
        EventQueue queue = new EventQueue(2);
        queue.pushChar('1');
        queue.pushChar('2');
        queue.pushChar('3');
        assertEquals(2, queue.size());

        ByteBuffer first = event(queue, 64);
        first.getInt();
        first.getInt();
        assertEquals('2', first.getInt());

        ByteBuffer second = event(queue, 64);
        second.getInt();
        second.getInt();
        assertEquals('3', second.getInt());
        assertTrue(queue.size() == 0);
    }

    @Test
    void pendingInterruptIsDeliveredBeforeQueuedEventsAndNotConsumedFromQueue() {
        EventQueue queue = new EventQueue(8);
        queue.pushChar('A');
        AtomicBoolean pending = new AtomicBoolean(true);
        EventQueue.Pull interrupt = queue.pull(0, 64, new RunGuard(), () -> pending.getAndSet(false));
        assertEquals(EventQueue.PULL_EVENT, interrupt.status());
        ByteBuffer buffer = ByteBuffer.wrap(interrupt.data()).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(HostAbi.EV_INTERRUPT, buffer.getInt());
        assertEquals(0, buffer.getInt());
        assertEquals(8, interrupt.data().length);
        assertEquals(1, queue.size(), "the queued EV_CHAR must remain");
        assertFalse(pending.get());

        EventQueue.Pull next = queue.pull(0, 64, new RunGuard(), () -> pending.getAndSet(false));
        assertEquals(EventQueue.PULL_EVENT, next.status());
        assertEquals(HostAbi.EV_CHAR,
                ByteBuffer.wrap(next.data()).order(ByteOrder.LITTLE_ENDIAN).getInt());
    }
}
