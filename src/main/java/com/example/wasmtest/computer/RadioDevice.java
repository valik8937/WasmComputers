package com.example.wasmtest.computer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.Arrays;

/**
 * A radio transceiver peripheral. Programs tune it to a channel and exchange raw packets
 * with other radios on the same channel over a {@link RadioBus}:
 *
 * <ul>
 *     <li>{@code 1} SET_CHANNEL — request: 4-byte little-endian channel id</li>
 *     <li>{@code 2} GET_CHANNEL — response: 4-byte little-endian channel id</li>
 *     <li>{@code 3} SEND — request: packet payload bytes; delivered verbatim (binary safe)
 *         to every other radio on the current channel</li>
 * </ul>
 *
 * <p>Received packets queue up (bounded) and are retrieved non-blockingly with
 * {@code poll} / the {@code dev_poll} syscall; a too-small buffer reports
 * {@link PeripheralDevice#ERR_BUFFER_TOO_SMALL} and keeps the packet queued.</p>
 */
public final class RadioDevice implements PeripheralDevice {
    public static final int CMD_SET_CHANNEL = 1;
    public static final int CMD_GET_CHANNEL = 2;
    public static final int CMD_SEND = 3;

    private static final int ABI_VERSION = 1;
    /** Maximum queued incoming packets; additional packets are dropped. */
    public static final int MAX_QUEUED_PACKETS = 64;
    /** Maximum payload of one packet, mirroring the editor chunk bound. */
    public static final int MAX_PACKET_BYTES = EditorLimits.CHUNK_BYTES;

    private final RadioBus bus;
    private final String callsign;
    private final ArrayDeque<byte[]> inbox = new ArrayDeque<>();
    private volatile int channel;

    /** Creates a radio on the shared {@link RadioBus#GLOBAL} bus, channel {@code 0}. */
    public RadioDevice(String callsign) {
        this(RadioBus.GLOBAL, callsign, 0);
    }

    public RadioDevice(RadioBus bus, String callsign) {
        this(bus, callsign, 0);
    }

    public RadioDevice(RadioBus bus, String callsign, int channel) {
        this.bus = bus;
        this.callsign = callsign == null || callsign.isEmpty() ? "radio" : callsign;
        this.channel = channel;
        bus.register(this);
    }

    public String callsign() {
        return callsign;
    }

    /** Current channel id this radio is subscribed to. */
    public int channel() {
        return channel;
    }

    @Override
    public int typeId() {
        return TYPE_RADIO;
    }

    @Override
    public String name() {
        return "radio:" + callsign;
    }

    @Override
    public int abiVersion() {
        return ABI_VERSION;
    }

    @Override
    public int status() {
        return 0;
    }

    @Override
    public int ioctl(int cmd, byte[] request, byte[] response) {
        byte[] req = request == null ? new byte[0] : request;
        return switch (cmd) {
            case CMD_SET_CHANNEL -> {
                if (req.length < 4) {
                    yield ERR_INVALID_ARG;
                }
                int newChannel = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN).getInt(0);
                int oldChannel = channel;
                channel = newChannel;
                bus.move(this, oldChannel, newChannel);
                yield 0;
            }
            case CMD_GET_CHANNEL -> {
                if (response.length < 4) {
                    yield ERR_BUFFER_TOO_SMALL;
                }
                ByteBuffer.wrap(response).order(ByteOrder.LITTLE_ENDIAN).putInt(0, channel);
                yield 4;
            }
            case CMD_SEND -> {
                if (req.length > MAX_PACKET_BYTES || req.length == 0) {
                    yield ERR_INVALID_ARG;
                }
                bus.broadcast(this, channel, Arrays.copyOf(req, req.length));
                yield 0;
            }
            default -> ERR_UNSUPPORTED;
        };
    }

    /** Called by the bus with a broadcast packet. Drops packets when the inbox is full. */
    void receive(byte[] payload) {
        synchronized (inbox) {
            if (inbox.size() >= MAX_QUEUED_PACKETS) {
                return;
            }
            inbox.addLast(Arrays.copyOf(payload, payload.length));
        }
    }

    @Override
    public int poll(byte[] out) {
        byte[] packet;
        synchronized (inbox) {
            packet = inbox.peekFirst();
            if (packet == null) {
                return 0;
            }
            if (out.length < packet.length) {
                return ERR_BUFFER_TOO_SMALL;
            }
            inbox.pollFirst();
        }
        System.arraycopy(packet, 0, out, 0, packet.length);
        return packet.length;
    }

    /** Number of packets currently queued (diagnostics/tests). */
    public int queuedPackets() {
        synchronized (inbox) {
            return inbox.size();
        }
    }

    @Override
    public void close() {
        bus.unregister(this);
    }
}
