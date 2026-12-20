package com.example.wasmtest.computer;

import com.example.wasmtest.ServerLimits;
import com.example.wasmtest.component.ComponentType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stage 2: peripheral bus syscalls (dev_count/info/ioctl/poll), disk + radio devices. */
class PeripheralBusTest {
    @AfterEach
    void resetLimits() {
        ServerLimits.resetToDefaults();
    }

    /** Test-only loopback device: ioctl command 1 echoes the request, poll dequeues events. */
    static final class LoopbackDevice implements PeripheralDevice {
        static final int CMD_ECHO = 1;
        final ArrayDeque<byte[]> events = new ArrayDeque<>();

        void push(String text) {
            events.addLast(text.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public int typeId() {
            return 99;
        }

        @Override
        public String name() {
            return "loopback";
        }

        @Override
        public int abiVersion() {
            return 1;
        }

        @Override
        public int status() {
            return 0;
        }

        @Override
        public int ioctl(int cmd, byte[] request, byte[] response) {
            if (cmd != CMD_ECHO) {
                return ERR_UNSUPPORTED;
            }
            int copied = Math.min(request.length, response.length);
            System.arraycopy(request, 0, response, 0, copied);
            return copied;
        }

        @Override
        public int poll(byte[] out) {
            byte[] event = events.peekFirst();
            if (event == null) {
                return 0;
            }
            if (out.length < event.length) {
                return ERR_BUFFER_TOO_SMALL;
            }
            events.pollFirst();
            System.arraycopy(event, 0, out, 0, event.length);
            return event.length;
        }
    }

    private static ComputerFilesystem filesystemWith(ComponentType... types) {
        ComputerFilesystem filesystem = new ComputerFilesystem();
        List<MountedDrive> drives = new ArrayList<>();
        int slot = ComputerCaseBlockEntity.SLOT_SSD;
        for (ComponentType type : types) {
            drives.add(new MountedDrive(slot++, type, new VirtualFileSystem(MountedDrive.capacityFor(type))));
        }
        filesystem.setDrives(drives);
        filesystem.setCwd(filesystem.homePath());
        return filesystem;
    }

    private static byte[] leInt(int value) {
        return ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(0, value).array();
    }

    @Test
    void devBusHappyPathFromGuest() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        LoopbackDevice loopback = new LoopbackDevice();
        loopback.push("event!");

        String wat = """
                (module
                  (import "env" "print" (func $print (param i32 i32)))
                  (import "env" "dev_count" (func $count (result i32)))
                  (import "env" "dev_info" (func $info (param i32 i32 i32) (result i32)))
                  (import "env" "dev_ioctl" (func $ioctl (param i32 i32 i32 i32 i32 i32) (result i32)))
                  (import "env" "dev_poll" (func $poll (param i32 i32 i32) (result i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "ping")
                  (data (i32.const 64) "EMPTY\\n")
                  (data (i32.const 200) "\\n")
                  (data (i32.const 1024) "0123456789")
                  (func (export "run")
                    (local $n i32)
                    (local.set $n (call $count))
                    (call $print (i32.add (i32.const 1024) (local.get $n)) (i32.const 1))
                    (local.set $n (call $info (i32.const 0) (i32.const 256) (i32.const 128)))
                    (call $print (i32.const 256) (local.get $n))
                    (local.set $n (call $ioctl (i32.const 0) (i32.const 3) (i32.const 0) (i32.const 0) (i32.const 512) (i32.const 64)))
                    (call $print (i32.const 512) (local.get $n))
                    (call $print (i32.const 200) (i32.const 1))
                    (local.set $n (call $info (i32.const 1) (i32.const 256) (i32.const 128)))
                    (call $print (i32.const 256) (local.get $n))
                    (local.set $n (call $ioctl (i32.const 1) (i32.const 1) (i32.const 0) (i32.const 4) (i32.const 512) (i32.const 64)))
                    (call $print (i32.const 512) (local.get $n))
                    (local.set $n (call $poll (i32.const 1) (i32.const 768) (i32.const 64)))
                    (call $print (i32.const 768) (local.get $n))
                    (if (i32.eq (call $poll (i32.const 1) (i32.const 768) (i32.const 64)) (i32.const 0))
                      (then (call $print (i32.const 64) (i32.const 6))))))
                """;
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute("bus.wat",
                wat.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append,
                ComputerRuntime.ExecutionLimits.defaults(), new RunGuard(), List.of(loopback));
        assertTrue(result.ok(), result.error());
        String output = out.toString();
        assertTrue(output.startsWith("2type=1 name=disk:/mnt/ssd abi=1 status=0\n"), output);
        assertTrue(output.contains("/mnt/ssd\n"), output);
        assertTrue(output.contains("type=99 name=loopback abi=1 status=0\n"), output);
        assertTrue(output.contains("pingevent!EMPTY\n"), output);
    }

    @Test
    void emptySlotUnsupportedCommandAndSmallBuffer() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        LoopbackDevice loopback = new LoopbackDevice();
        loopback.push("toolongevent");

        String wat = """
                (module
                  (import "env" "print" (func $print (param i32 i32)))
                  (import "env" "dev_info" (func $info (param i32 i32 i32) (result i32)))
                  (import "env" "dev_ioctl" (func $ioctl (param i32 i32 i32 i32 i32 i32) (result i32)))
                  (import "env" "dev_poll" (func $poll (param i32 i32 i32) (result i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "N")
                  (data (i32.const 32) "U")
                  (data (i32.const 64) "B")
                  (func (export "run")
                    (local $r i32)
                    (local.set $r (call $info (i32.const 99) (i32.const 256) (i32.const 128)))
                    (if (i32.eq (local.get $r) (i32.const -1)) (then (call $print (i32.const 0) (i32.const 1))))
                    (local.set $r (call $ioctl (i32.const 99) (i32.const 1) (i32.const 0) (i32.const 0) (i32.const 512) (i32.const 16)))
                    (if (i32.eq (local.get $r) (i32.const -1)) (then (call $print (i32.const 0) (i32.const 1))))
                    (local.set $r (call $poll (i32.const 99) (i32.const 256) (i32.const 16)))
                    (if (i32.eq (local.get $r) (i32.const -1)) (then (call $print (i32.const 0) (i32.const 1))))
                    (local.set $r (call $ioctl (i32.const 0) (i32.const 999) (i32.const 0) (i32.const 0) (i32.const 512) (i32.const 16)))
                    (if (i32.eq (local.get $r) (i32.const -2)) (then (call $print (i32.const 32) (i32.const 1))))
                    (local.set $r (call $info (i32.const 0) (i32.const 256) (i32.const 4)))
                    (if (i32.eq (local.get $r) (i32.const -3)) (then (call $print (i32.const 64) (i32.const 1))))
                    (local.set $r (call $poll (i32.const 1) (i32.const 256) (i32.const 4)))
                    (if (i32.eq (local.get $r) (i32.const -3)) (then (call $print (i32.const 64) (i32.const 1))))
                    (local.set $r (call $poll (i32.const 1) (i32.const 256) (i32.const 64)))
                    (call $print (i32.const 256) (local.get $r))))
                """;
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute("bus-errors.wat",
                wat.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append,
                ComputerRuntime.ExecutionLimits.defaults(), new RunGuard(), List.of(loopback));
        assertTrue(result.ok(), result.error());
        assertEquals("NNNUBBtoolongevent", out.toString());
    }

    @Test
    void staleGenerationBlocksDeviceCalls() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        String wat = "(module (import \"env\" \"dev_count\" (func $count (result i32)))"
                + " (memory (export \"memory\") 1) (func (export \"run\") (drop (call $count))))";
        RunGuard cancelled = new RunGuard();
        cancelled.cancel();
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute("bus.wat",
                wat.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append,
                ComputerRuntime.ExecutionLimits.defaults(), cancelled, List.of(new LoopbackDevice()));
        assertTrue(result.interrupted(), "cancelled run must not query devices, got " + result);
        assertEquals("", out.toString());
    }

    @Test
    void diskDeviceReportsCapacityUsedAndMount() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        DiskDevice disk = new DiskDevice(filesystem.drives().get(0));
        assertEquals(PeripheralDevice.TYPE_DISK, disk.typeId());
        assertEquals(1, disk.abiVersion());
        assertEquals(0, disk.status());
        assertEquals("disk:/mnt/ssd", disk.name());

        byte[] resp = new byte[16];
        assertEquals(8, disk.ioctl(DiskDevice.CMD_GET_CAPACITY, new byte[0], resp));
        assertEquals(VirtualFileSystem.SSD_CAPACITY,
                ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN).getLong(0));
        assertEquals(8, disk.ioctl(DiskDevice.CMD_GET_USED, new byte[0], resp));
        assertEquals(0L, ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN).getLong(0));

        assertNull(filesystem.writeFile("/mnt/ssd/blob.bin", new byte[100]));
        assertEquals(8, disk.ioctl(DiskDevice.CMD_GET_USED, new byte[0], resp));
        assertEquals(100L, ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN).getLong(0));

        byte[] mountResp = new byte[64];
        int mountLen = disk.ioctl(DiskDevice.CMD_GET_MOUNT, new byte[0], mountResp);
        assertEquals("/mnt/ssd", new String(mountResp, 0, mountLen, StandardCharsets.UTF_8));
        assertEquals(PeripheralDevice.ERR_UNSUPPORTED, disk.ioctl(999, new byte[0], resp));
        assertEquals(PeripheralDevice.ERR_BUFFER_TOO_SMALL,
                disk.ioctl(DiskDevice.CMD_GET_CAPACITY, new byte[0], new byte[4]));
        assertEquals(0, disk.poll(new byte[16]));
    }

    @Test
    void radioDevicesExchangePacketsByChannel() {
        RadioBus bus = new RadioBus();
        RadioDevice alice = new RadioDevice(bus, "alice", 7);
        RadioDevice bob = new RadioDevice(bus, "bob", 7);
        RadioDevice carol = new RadioDevice(bus, "carol", 8);
        byte[] resp = new byte[16];
        byte[] out = new byte[64];

        assertEquals(0, alice.ioctl(RadioDevice.CMD_SEND,
                "hello radio".getBytes(StandardCharsets.UTF_8), resp));
        int len = bob.poll(out);
        assertEquals("hello radio", new String(out, 0, len, StandardCharsets.UTF_8));
        assertEquals(0, carol.poll(out), "other channel must not hear the packet");
        assertEquals(0, alice.poll(out), "sender must not receive its own packet");

        // Too-small poll buffer keeps the packet queued.
        assertEquals(0, alice.ioctl(RadioDevice.CMD_SEND,
                "packet".getBytes(StandardCharsets.UTF_8), resp));
        assertEquals(PeripheralDevice.ERR_BUFFER_TOO_SMALL, bob.poll(new byte[2]));
        assertEquals(1, bob.queuedPackets());
        len = bob.poll(out);
        assertEquals("packet", new String(out, 0, len, StandardCharsets.UTF_8));

        // Channel switch moves the subscription.
        assertEquals(0, bob.ioctl(RadioDevice.CMD_SET_CHANNEL, leInt(8), resp));
        assertEquals(0, alice.ioctl(RadioDevice.CMD_SEND,
                "ch7-only".getBytes(StandardCharsets.UTF_8), resp));
        assertEquals(0, bob.poll(out), "bob left channel 7 and must miss alice's packet");
        assertEquals(0, carol.poll(out));
        assertEquals(0, carol.ioctl(RadioDevice.CMD_SEND,
                "again".getBytes(StandardCharsets.UTF_8), resp));
        len = bob.poll(out);
        assertEquals("again", new String(out, 0, len, StandardCharsets.UTF_8));

        byte[] channelResp = new byte[4];
        assertEquals(4, carol.ioctl(RadioDevice.CMD_GET_CHANNEL, new byte[0], channelResp));
        assertEquals(8, ByteBuffer.wrap(channelResp).order(ByteOrder.LITTLE_ENDIAN).getInt(0));
        assertEquals(PeripheralDevice.ERR_UNSUPPORTED, carol.ioctl(999, new byte[0], resp));

        bob.close();
        assertEquals(0, bus.subscriberCount(8) - 1);
    }

    @Test
    void radioPacketReachesGuestOverDevPoll() {
        RadioBus bus = new RadioBus();
        RadioDevice sender = new RadioDevice(bus, "sender", 3);
        RadioDevice receiver = new RadioDevice(bus, "receiver", 3);
        assertEquals(0, sender.ioctl(RadioDevice.CMD_SEND,
                "guest-radio".getBytes(StandardCharsets.UTF_8), new byte[4]));

        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        String wat = """
                (module
                  (import "env" "print" (func $print (param i32 i32)))
                  (import "env" "dev_poll" (func $poll (param i32 i32 i32) (result i32)))
                  (memory (export "memory") 1)
                  (func (export "run")
                    (local $n i32)
                    (local.set $n (call $poll (i32.const 1) (i32.const 128) (i32.const 64)))
                    (call $print (i32.const 128) (local.get $n))))
                """;
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute("radio.wat",
                wat.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append,
                ComputerRuntime.ExecutionLimits.defaults(), new RunGuard(), List.of(receiver));
        assertTrue(result.ok(), result.error());
        assertEquals("guest-radio", out.toString());
    }

    @Test
    void internetCardLimitsDefaultOffAndClamp() {
        ServerLimits.resetToDefaults();
        assertFalse(ServerLimits.internetCardEnabled());
        assertEquals(1024L * 1024L, ServerLimits.httpMaxResponseBodyBytes());
        assertEquals(10_000L, ServerLimits.httpTimeoutMillis());
        assertEquals(60, ServerLimits.httpRatePerMinute());

        ServerLimits.setInternetCardEnabled(true);
        assertTrue(ServerLimits.internetCardEnabled());

        ServerLimits.setHttpLimits(0L, 0L, 0);
        assertEquals(ServerLimits.MIN_HTTP_MAX_RESPONSE_BODY_BYTES, ServerLimits.httpMaxResponseBodyBytes());
        assertEquals(ServerLimits.MIN_HTTP_TIMEOUT_MILLIS, ServerLimits.httpTimeoutMillis());
        assertEquals(ServerLimits.MIN_HTTP_RATE_PER_MINUTE, ServerLimits.httpRatePerMinute());

        ServerLimits.setHttpLimits(Long.MAX_VALUE, Long.MAX_VALUE, Integer.MAX_VALUE);
        assertEquals(ServerLimits.MAX_HTTP_MAX_RESPONSE_BODY_BYTES, ServerLimits.httpMaxResponseBodyBytes());
        assertEquals(ServerLimits.MAX_HTTP_TIMEOUT_MILLIS, ServerLimits.httpTimeoutMillis());
        assertEquals(ServerLimits.MAX_HTTP_RATE_PER_MINUTE, ServerLimits.httpRatePerMinute());

        byte[] sanity = "ok".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(sanity, Arrays.copyOf(sanity, sanity.length));
        assertNotNull(ServerLimits.httpMaxResponseBodyBytes());
    }
}
