package com.example.wasmtest.computer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;

/**
 * Bounded FIFO queue of raw input events for one computer session. Events are encoded
 * on demand in the v2 wire format:
 *
 * <pre>
 * u32 type (little endian)
 * u32 payload_len (little endian)
 * u8  payload[payload_len]
 * u8  padding[0..3] (zero bytes, aligned to 4)
 * </pre>
 */
public final class EventQueue {
    public static final int DEFAULT_CAPACITY = 1024;

    public static final int PULL_EVENT = 0;
    public static final int PULL_TIMEOUT = 1;
    public static final int PULL_TOO_SMALL = AbiV2.ERANGE;

    private static final long MAX_WAIT_SLICE_MS = 10L;

    public record Event(int type, byte[] payload) {
        public Event {
            payload = payload == null ? new byte[0] : payload.clone();
        }

        public byte[] encode() {
            int padded = (payload.length + 3) & ~3;
            ByteBuffer buffer = ByteBuffer.allocate(AbiV2.EVENT_HEADER_SIZE + padded)
                    .order(ByteOrder.LITTLE_ENDIAN);
            buffer.putInt(type);
            buffer.putInt(payload.length);
            buffer.put(payload);
            return buffer.array();
        }
    }

    public record Pull(int status, byte[] data) {
        public static Pull event(byte[] data) {
            return new Pull(PULL_EVENT, data);
        }

        public static Pull timeout() {
            return new Pull(PULL_TIMEOUT, null);
        }

        public static Pull tooSmall() {
            return new Pull(AbiV2.ERANGE, null);
        }
    }

    private final ArrayDeque<Event> queue = new ArrayDeque<>();
    private final int capacity;

    public EventQueue() {
        this(DEFAULT_CAPACITY);
    }

    public EventQueue(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be at least 1");
        }
        this.capacity = capacity;
    }

    public synchronized void pushKeyDown(int keyCode, int scancode, int modifiers) {
        ByteBuffer payload = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        payload.putInt(keyCode);
        payload.putInt(scancode);
        payload.putInt(modifiers);
        offer(new Event(AbiV2.EV_KEY_DOWN, payload.array()));
    }

    public synchronized void pushChar(int codepoint) {
        ByteBuffer payload = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
        payload.putInt(codepoint);
        offer(new Event(AbiV2.EV_CHAR, payload.array()));
    }

    public synchronized void pushPaste(byte[] utf8) {
        byte[] source = utf8 == null ? new byte[0] : utf8;
        int length = Math.min(source.length, AbiV2.MAX_EVENT_PASTE_BYTES);
        byte[] payload = new byte[length];
        System.arraycopy(source, 0, payload, 0, length);
        offer(new Event(AbiV2.EV_PASTE, payload));
    }

    public synchronized void pushPaste(String text) {
        pushPaste(text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8));
    }

    public synchronized void pushScroll(int delta) {
        ByteBuffer payload = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
        payload.putInt(delta);
        offer(new Event(AbiV2.EV_SCROLL, payload.array()));
    }

    public synchronized void pushResize(int width, int height) {
        ByteBuffer payload = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        payload.putInt(width);
        payload.putInt(height);
        offer(new Event(AbiV2.EV_RESIZE, payload.array()));
    }

    public synchronized void pushInterrupt() {
        offer(new Event(AbiV2.EV_INTERRUPT, new byte[0]));
    }

    private void offer(Event event) {
        if (queue.size() >= capacity) {
            queue.pollFirst();
        }
        queue.addLast(event);
        notifyAll();
    }

    public synchronized int size() {
        return queue.size();
    }

    public synchronized int capacity() {
        return capacity;
    }

    public synchronized void clear() {
        queue.clear();
        notifyAll();
    }

    /** Non-blocking removal of the oldest event, or {@code null} when the queue is empty. */
    public synchronized Event poll() {
        return queue.pollFirst();
    }

    /** Non-blocking peek of the oldest event, or {@code null} when the queue is empty. */
    public synchronized Event peek() {
        return queue.peekFirst();
    }

    /**
     * Waits for the next event and removes it only when it fits into {@code cap} bytes.
     * A too-small event stays at the head of the queue ({@link #PULL_TOO_SMALL}).
     *
     * @param timeoutMs {@code 0} non-blocking, {@code > 0} bounded wait, {@code < 0} infinite
     */
    public synchronized Pull pull(int timeoutMs, int cap, RunGuard guard) {
        guard.requireActive();
        if (timeoutMs == 0) {
            if (queue.isEmpty()) {
                return Pull.timeout();
            }
            return takeHeadIfFits(cap);
        }
        long deadline = timeoutMs < 0
                ? Long.MAX_VALUE
                : System.nanoTime() + timeoutMs * 1_000_000L;
        while (true) {
            guard.requireActive();
            if (!queue.isEmpty()) {
                return takeHeadIfFits(cap);
            }
            long now = System.nanoTime();
            if (deadline != Long.MAX_VALUE && now >= deadline) {
                return Pull.timeout();
            }
            long waitMs = MAX_WAIT_SLICE_MS;
            if (deadline != Long.MAX_VALUE) {
                long remainingMs = Math.max(1L, (deadline - now) / 1_000_000L);
                waitMs = Math.min(waitMs, remainingMs);
            }
            try {
                wait(waitMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                guard.requireActive();
                throw new IllegalStateException("event wait interrupted", e);
            }
        }
    }

    private Pull takeHeadIfFits(int cap) {
        Event head = queue.peekFirst();
        if (head == null) {
            return Pull.timeout();
        }
        byte[] encoded = head.encode();
        if (cap < 0 || encoded.length > cap) {
            return Pull.tooSmall();
        }
        queue.pollFirst();
        return Pull.event(encoded);
    }
}
