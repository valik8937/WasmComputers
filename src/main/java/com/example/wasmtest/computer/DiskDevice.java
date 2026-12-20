package com.example.wasmtest.computer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * A mounted physical drive exposed on the peripheral bus as a {@link PeripheralDevice#TYPE_DISK}
 * device. Every installed drive (SSD, HDD, USB flash and the BIOS flash) is registered this
 * way, in slot order, before any additional devices a run may be given.
 *
 * <p>ioctl commands:</p>
 * <ul>
 *     <li>{@code 1} GET_CAPACITY — response: 8-byte little-endian capacity in bytes</li>
 *     <li>{@code 2} GET_USED — response: 8-byte little-endian used bytes</li>
 *     <li>{@code 3} GET_MOUNT — response: UTF-8 mount path such as {@code /mnt/ssd}</li>
 * </ul>
 * Disks generate no events, so {@code poll} always reports "no event".
 */
public final class DiskDevice implements PeripheralDevice {
    public static final int CMD_GET_CAPACITY = 1;
    public static final int CMD_GET_USED = 2;
    public static final int CMD_GET_MOUNT = 3;

    private static final int ABI_VERSION = 1;

    private final MountedDrive drive;

    public DiskDevice(MountedDrive drive) {
        this.drive = drive;
    }

    public MountedDrive drive() {
        return drive;
    }

    @Override
    public int typeId() {
        return TYPE_DISK;
    }

    @Override
    public String name() {
        return "disk:" + drive.mountPath();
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
        return switch (cmd) {
            case CMD_GET_CAPACITY -> putLong(response, drive.filesystem().capacityBytes());
            case CMD_GET_USED -> putLong(response, drive.filesystem().usedBytes());
            case CMD_GET_MOUNT -> {
                byte[] mount = drive.mountPath().getBytes(StandardCharsets.UTF_8);
                if (response.length < mount.length) {
                    yield ERR_BUFFER_TOO_SMALL;
                }
                System.arraycopy(mount, 0, response, 0, mount.length);
                yield mount.length;
            }
            default -> ERR_UNSUPPORTED;
        };
    }

    private static int putLong(byte[] response, long value) {
        if (response.length < 8) {
            return ERR_BUFFER_TOO_SMALL;
        }
        ByteBuffer.wrap(response).order(ByteOrder.LITTLE_ENDIAN).putLong(0, value);
        return 8;
    }

    @Override
    public int poll(byte[] out) {
        return 0;
    }
}
