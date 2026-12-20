package com.example.wasmtest.computer;

import com.example.wasmtest.ServerLimits;

import com.example.wasmtest.component.ComponentType;

/**
 * A physical storage component installed in one computer slot together with its own
 * hierarchical filesystem. The mount name (for example {@code ssd} or {@code bios}) is
 * assigned by {@link ComputerFilesystem} when the drive layout changes.
 */
public final class MountedDrive {
    private final int slot;
    private final ComponentType type;
    private final VirtualFileSystem filesystem;
    private String mountName;

    public MountedDrive(int slot, ComponentType type, VirtualFileSystem filesystem) {
        this.slot = slot;
        this.type = type;
        this.filesystem = filesystem;
    }

    public int slot() {
        return slot;
    }

    public ComponentType type() {
        return type;
    }

    public VirtualFileSystem filesystem() {
        return filesystem;
    }

    public String mountName() {
        if (mountName == null) {
            String base = baseName(type);
            return base == null ? "drive" : base;
        }
        return mountName;
    }

    void setMountName(String mountName) {
        this.mountName = mountName;
    }

    /** Filesystem path of the drive root, for example {@code /mnt/ssd}. */
    public String mountPath() {
        return ComputerFilesystem.MOUNT_ROOT + "/" + mountName();
    }

    /** Base name used for automatic mount points. */
    public static String baseName(ComponentType type) {
        if (type == null) {
            return null;
        }
        return switch (type) {
            case SSD -> "ssd";
            case HDD -> "hdd";
            case FLASH_DRIVE -> "flash";
            case BIOS_FLASH_DRIVE -> "bios";
            default -> null;
        };
    }

    public static boolean isStorage(ComponentType type) {
        return baseName(type) != null;
    }

    public static int capacityFor(ComponentType type) {
        if (type == null) {
            return 0;
        }
        long nominal = switch (type) {
            case SSD -> VirtualFileSystem.SSD_CAPACITY;
            case HDD -> VirtualFileSystem.HDD_CAPACITY;
            case FLASH_DRIVE -> VirtualFileSystem.FLASH_CAPACITY;
            case BIOS_FLASH_DRIVE -> VirtualFileSystem.BIOS_FLASH_CAPACITY;
            default -> 0L;
        };
        long capped = Math.min(nominal, ServerLimits.maxDiskSizeBytes());
        return (int) Math.max(0L, Math.min(capped, Integer.MAX_VALUE));
    }
}
