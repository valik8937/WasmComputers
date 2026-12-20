package com.example.wasmtest.computer;

import com.example.wasmtest.ServerLimits;

import com.example.wasmtest.i18n.ModLang;

import java.util.ArrayList;
import java.util.List;

/**
 * Immutable snapshot of the components installed in a computer case.
 */
public record HardwareInfo(int cpu, int ram, int gpu, int ssd, int hdd, int flash, int biosFlash) {
    public static final HardwareInfo EMPTY = new HardwareInfo(0, 0, 0, 0, 0, 0, 0);
    /** WASM linear-memory page size (64 KiB). */
    public static final long WASM_PAGE_BYTES = 65536L;
    /** Memory installed by one RAM module (16 MiB = 256 WASM pages). */
    public static final long RAM_STICK_BYTES = 16L * 1024L * 1024L;
    public static final int RAM_STICK_PAGES = (int) (RAM_STICK_BYTES / WASM_PAGE_BYTES);

    /** Total installed RAM in bytes, capped by the server {@code maxRam} setting. */
    public long ramBytes() {
        long installed = (long) Math.max(0, ram) * RAM_STICK_BYTES;
        return Math.min(installed, ServerLimits.maxRamBytes());
    }

    /** Maximum WASM memory pages for this machine (at least one page, capped by RAM and config). */
    public int ramPages() {
        int pages = (int) (ramBytes() / WASM_PAGE_BYTES);
        int maxConfigPages = (int) (ServerLimits.maxRamBytes() / WASM_PAGE_BYTES);
        pages = Math.min(pages, maxConfigPages);
        return Math.max(1, pages);
    }

    /** Total capacity of all physically installed drives, capped by {@code maxDiskSize}. */
    public int storageBytes() {
        long total = (long) flash * MountedDrive.capacityFor(com.example.wasmtest.component.ComponentType.FLASH_DRIVE)
                + (long) biosFlash * MountedDrive.capacityFor(com.example.wasmtest.component.ComponentType.BIOS_FLASH_DRIVE)
                + (long) ssd * MountedDrive.capacityFor(com.example.wasmtest.component.ComponentType.SSD)
                + (long) hdd * MountedDrive.capacityFor(com.example.wasmtest.component.ComponentType.HDD);
        return (int) Math.min(total, Integer.MAX_VALUE);
    }

    public List<String> missingForBoot() {
        List<String> missing = new ArrayList<>();
        if (cpu < 1) {
            missing.add(ModLang.tr("hardware.wasmtest.cpu"));
        }
        if (ram < 1) {
            missing.add(ModLang.tr("hardware.wasmtest.ram"));
        }
        if (gpu < 1) {
            missing.add(ModLang.tr("hardware.wasmtest.gpu"));
        }
        if (biosFlash < 1) {
            missing.add(ModLang.tr("hardware.wasmtest.bios"));
        }
        return missing;
    }

    public boolean canBoot() {
        return missingForBoot().isEmpty();
    }
}
