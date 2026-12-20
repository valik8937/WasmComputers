package com.example.wasmtest.computer;

/**
 * A peripheral device attachable to a computer and reachable from guest programs through
 * the {@code dev_count} / {@code dev_info} / {@code dev_ioctl} / {@code dev_poll} syscalls.
 *
 * <p>Pure Java (no Minecraft/Forge types) so devices can be unit tested and shared between
 * the in-game runtime and plain JUnit tests. Implementations must be non-blocking: calls
 * happen under the run's {@link RunGuard} monitor, so a device that would wait for the
 * network should instead report "no event yet" from {@link #poll} and let the guest retry.</p>
 *
 * <p>Result convention for {@link #ioctl} and {@link #poll}: a non-negative value is a
 * length in bytes; negative values are the stable {@code ERR_*} codes below. When a buffer
 * is too small the implementation must return {@link #ERR_BUFFER_TOO_SMALL} without
 * consuming input or dropping a pending event.</p>
 */
public interface PeripheralDevice {
    /** Storage device (mounted drives, including the BIOS flash). */
    int TYPE_DISK = 1;
    /** Radio transceiver. */
    int TYPE_RADIO = 2;
    /** Network (internet) card. Reserved; not yet implemented. */
    int TYPE_NET = 3;
    /** Redstone interface. Reserved. */
    int TYPE_REDSTONE = 4;

    /** No device in the requested slot. */
    int ERR_NO_DEVICE = -1;
    /** The device does not support this command. */
    int ERR_UNSUPPORTED = -2;
    /** The supplied output buffer is too small for the result. */
    int ERR_BUFFER_TOO_SMALL = -3;
    /** Invalid argument (bad length, malformed request, ...). */
    int ERR_INVALID_ARG = -4;

    /** Stable numeric device type, see the {@code TYPE_*} constants. */
    int typeId();

    /** Human readable device name, e.g. {@code "disk:/mnt/ssd"} or {@code "radio:alice"}. */
    String name();

    /** Peripheral ABI version implemented by this device. */
    int abiVersion();

    /** Device status: {@code 0} means ready; positive values are device specific. */
    int status();

    /**
     * Executes a device specific command.
     *
     * @param cmd      device specific command id
     * @param request  request bytes (may be empty, never {@code null} from the runtime)
     * @param response output buffer filled with the response payload
     * @return response length written to {@code response}, or a negative {@code ERR_*} code
     */
    int ioctl(int cmd, byte[] request, byte[] response);

    /**
     * Non-blocking read of the next device event (for example a received radio packet).
     *
     * @param out event buffer
     * @return event length written to {@code out}, {@code 0} when no event is pending
     *         (leaving {@code out} untouched), or {@link #ERR_BUFFER_TOO_SMALL} when the
     *         pending event does not fit (the event stays queued)
     */
    int poll(byte[] out);

    /** Releases bus registrations and resources. Called by owners, never by guests. */
    default void close() {
    }
}
