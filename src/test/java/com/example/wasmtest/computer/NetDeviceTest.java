package com.example.wasmtest.computer;

import com.example.wasmtest.ServerLimits;
import com.example.wasmtest.component.ComponentType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Internet card device: disabled by default, SSRF-blocked before any traffic, bounded
 * by the server timeout/body/rate limits, and reachable from guests via dev_ioctl.
 */
class NetDeviceTest {
    @AfterEach
    void resetLimits() {
        ServerLimits.resetToDefaults();
    }

    private static byte[] url(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static int stateOf(NetDevice device) {
        byte[] resp = new byte[16];
        assertEquals(12, device.ioctl(NetDevice.CMD_GET_STATUS, new byte[0], resp));
        return ByteBuffer.wrap(resp).order(ByteOrder.LITTLE_ENDIAN).getInt(0);
    }

    @Test
    void disabledByDefaultRejectsDownloads() {
        ServerLimits.resetToDefaults();
        NetDevice device = new NetDevice();
        assertEquals(PeripheralDevice.TYPE_NET, device.typeId());
        assertEquals("net:internet", device.name());
        assertEquals(NetDevice.ERR_DISABLED,
                device.ioctl(NetDevice.CMD_HTTP_GET, url("http://example.com/"), new byte[16]));
        assertEquals(NetDevice.STATE_IDLE, stateOf(device));
        assertEquals(PeripheralDevice.ERR_INVALID_ARG,
                device.ioctl(NetDevice.CMD_READ_BODY, new byte[8], new byte[16]));
        device.close();
    }

    @Test
    void enabledCardBlocksSsrFTargetsBeforeConnecting() {
        ServerLimits.setInternetCardEnabled(true);
        NetDevice device = new NetDevice();
        String[] blocked = {
                "http://localhost/admin",
                "http://127.0.0.1/latest/meta-data/",
                "https://[::1]/",
                "http://192.168.1.1/router",
                "http://10.0.0.5/",
                "http://169.254.169.254/latest/meta-data/",
        };
        for (String target : blocked) {
            assertEquals(NetDevice.ERR_BLOCKED,
                    device.ioctl(NetDevice.CMD_HTTP_GET, url(target), new byte[16]), target);
        }
        assertEquals(PeripheralDevice.ERR_INVALID_ARG,
                device.ioctl(NetDevice.CMD_HTTP_GET, url("ftp://8.8.8.8/file"), new byte[16]));
        assertEquals(PeripheralDevice.ERR_INVALID_ARG,
                device.ioctl(NetDevice.CMD_HTTP_GET, url("http://user:pass@8.8.8.8/"), new byte[16]));
        assertEquals(PeripheralDevice.ERR_UNSUPPORTED,
                device.ioctl(999, new byte[0], new byte[16]));
        assertEquals(NetDevice.STATE_IDLE, stateOf(device),
                "blocked requests must not start a download");
        device.close();
    }

    @Test
    void publicFetchTerminatesAndRateLimitApplies() throws Exception {
        ServerLimits.setInternetCardEnabled(true);
        ServerLimits.setHttpLimits(ServerLimits.DEFAULT_HTTP_MAX_RESPONSE_BODY_BYTES, 100L, 1);
        NetDevice device = new NetDevice();
        int started = device.ioctl(NetDevice.CMD_HTTP_GET, url("http://8.8.8.8/"), new byte[16]);
        assertEquals(0, started, "a valid public URL starts an async download");

        long deadline = System.currentTimeMillis() + 15_000L;
        while (stateOf(device) == NetDevice.STATE_RUNNING && System.currentTimeMillis() < deadline) {
            Thread.sleep(25L);
        }
        assertTrue(stateOf(device) == NetDevice.STATE_DONE || stateOf(device) == NetDevice.STATE_FAILED,
                "download must terminate (offline sandbox usually fails it), state=" + stateOf(device));

        assertEquals(NetDevice.ERR_RATE_LIMITED,
                device.ioctl(NetDevice.CMD_HTTP_GET, url("http://8.8.8.8/again"), new byte[16]),
                "second request inside the same minute must hit the rate limit");
        device.close();
    }

    @Test
    void guestSeesSsrfBlockThroughDevIoctl() {
        ServerLimits.setInternetCardEnabled(true);
        ComputerFilesystem filesystem = new ComputerFilesystem();
        List<MountedDrive> drives = new ArrayList<>();
        drives.add(new MountedDrive(ComputerCaseBlockEntity.SLOT_SSD, ComponentType.SSD,
                new VirtualFileSystem(MountedDrive.capacityFor(ComponentType.SSD))));
        filesystem.setDrives(drives);
        filesystem.setCwd(filesystem.homePath());

        String wat = """
                (module
                  (import "env" "print" (func $print (param i32 i32)))
                  (import "env" "dev_ioctl" (func $ioctl (param i32 i32 i32 i32 i32 i32) (result i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "http://127.0.0.1/x")
                  (data (i32.const 64) "BLOCKED\\n")
                  (data (i32.const 128) "OTHER\\n")
                  (func (export "run")
                    (if (i32.eq (call $ioctl (i32.const 1) (i32.const 1) (i32.const 0) (i32.const 17) (i32.const 256) (i32.const 64)) (i32.const -11))
                      (then (call $print (i32.const 64) (i32.const 8)))
                      (else (call $print (i32.const 128) (i32.const 6))))))
                """;
        NetDevice net = new NetDevice();
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute("net.wat",
                wat.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append,
                ComputerRuntime.ExecutionLimits.defaults(), new RunGuard(), List.of(net));
        assertTrue(result.ok(), result.error());
        assertEquals("BLOCKED\n", out.toString());
        net.close();
    }

    @Test
    void cardsAreComponentsWithPeripheralSlots() {
        assertEquals("radio_card", ComponentType.RADIO.id());
        assertEquals("internet_card", ComponentType.INTERNET.id());
        assertFalse(MountedDrive.isStorage(ComponentType.RADIO));
        assertFalse(MountedDrive.isStorage(ComponentType.INTERNET));
        assertEquals(0, MountedDrive.capacityFor(ComponentType.RADIO));
        assertEquals(0, MountedDrive.capacityFor(ComponentType.INTERNET));
        assertEquals(9, ComputerCaseBlockEntity.SLOT_COUNT);
        assertEquals(8, ComputerCaseBlockEntity.SLOT_PERIPHERAL_2);
    }
}
