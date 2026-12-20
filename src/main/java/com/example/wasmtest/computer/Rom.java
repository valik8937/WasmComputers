package com.example.wasmtest.computer;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * Read-only built-in ROM that contains the firmware boot program and demo WASM programs.
 * Files live in {@code assets/wasmtest/rom/}.
 */
public final class Rom {
    public static final List<String> PROGRAMS = List.of("boot.wat", "hello.wat", "echo.wat", "fib.wat", "primes.wat", "count.wat");

    private Rom() {
    }

    public static List<String> list() {
        return PROGRAMS;
    }

    public static byte[] read(String name) {
        if (name == null || !PROGRAMS.contains(name)) {
            return null;
        }
        try (InputStream in = Rom.class.getResourceAsStream("/assets/wasmtest/rom/" + name)) {
            if (in == null) {
                return null;
            }
            return in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    public static byte[] boot() {
        return read("boot.wat");
    }

    /**
     * The BusyBox-style core binary written to fresh BIOS flash drives as
     * {@code /mnt/bios/core.wasm}. Built from {@code core/core.c} (see
     * {@code core/build.sh}); not part of the {@code /bin} ROM listing.
     */
    public static byte[] core() {
        try (InputStream in = Rom.class.getResourceAsStream("/assets/wasmtest/rom/core.wasm")) {
            if (in == null) {
                return null;
            }
            return in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }
}
