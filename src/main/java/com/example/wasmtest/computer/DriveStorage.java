package com.example.wasmtest.computer;

import com.example.wasmtest.component.ComponentType;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Persists each physical drive's filesystem in the world save under
 * {@code <world>/wasm_data/<uuid>/filesystem.wfs}.
 *
 * <p>Item NBT only stores the drive UUID and small metadata (format version and component
 * type). Older items that still carry a serialized {@code Filesystem} byte array are
 * migrated once into the file backend; the legacy blob is removed from NBT only after the
 * file image was written or backed up. Corrupt images are quarantined (never silently
 * discarded) and logged.</p>
 */
public final class DriveStorage {
    /** Legacy NBT key holding the serialized {@link VirtualFileSystem}; migration input only. */
    public static final String TAG_FILESYSTEM = "Filesystem";
    /** NBT key holding the drive UUID (stored as a UUID tag). */
    public static final String TAG_DRIVE_ID = "DriveId";
    /** NBT key holding the storage format version. */
    public static final String TAG_STORAGE_VERSION = "StorageVersion";
    /** NBT key recording which component type owns the image. */
    public static final String TAG_DRIVE_TYPE = "DriveType";

    /** Current on-disk {@code .wfs} image format version (header int after the magic). */
    public static final int STORAGE_VERSION = 2;
    /** Legacy {@code .wfs} header version written before format v2; migrated on load. */
    static final int LEGACY_STORAGE_VERSION_1 = 1;
    public static final String DATA_DIRECTORY = "wasm_data";
    public static final String IMAGE_FILE = "filesystem.wfs";
    public static final String TEMP_PREFIX = "filesystem";
    public static final String QUARANTINE_DIRECTORY = "quarantine";
    private static final int IMAGE_MAGIC = 0x57445331; // "WDS1"
    private static final int HEADER_BYTES = 8;

    // java.util.logging instead of slf4j: DriveStorage is exercised by plain JUnit tests
    // without the Minecraft/Forge classpath.
    private static final Log LOGGER = new Log();

    private static final class Log {
        void info(String format, Object... args) {
            java.util.logging.Logger.getLogger(DriveStorage.class.getName()).info(format(format, args));
        }
        void error(String format, Object... args) {
            Throwable error = null;
            if (args.length > 0 && args[args.length - 1] instanceof Throwable) {
                error = (Throwable) args[args.length - 1];
                args = Arrays.copyOf(args, args.length - 1);
            }
            java.util.logging.Logger.getLogger(DriveStorage.class.getName())
                    .log(java.util.logging.Level.SEVERE, format(format, args), error);
        }
        private static String format(String format, Object... args) {
            StringBuilder out = new StringBuilder();
            int argIndex = 0;
            for (int i = 0; i < format.length(); i++) {
                if (format.charAt(i) == '{' && i + 1 < format.length() && format.charAt(i + 1) == '}'
                        && argIndex < args.length) {
                    out.append(args[argIndex++]);
                    i++;
                } else {
                    out.append(format.charAt(i));
                }
            }
            return out.toString();
        }
    }

    private record Claim(Object owner, int slot) {
    }

    private static final Map<UUID, Claim> ACTIVE_CLAIMS = new ConcurrentHashMap<>();

    private DriveStorage() {
    }

    // ------------------------------------------------------------------
    // Item / NBT entry points
    // ------------------------------------------------------------------

    /**
     * Loads the filesystem for a drive item, creating metadata and migrating legacy NBT
     * data when needed.
     */
    public static VirtualFileSystem load(ItemStack stack, ComponentType type, Path dataRoot) {
        return loadFromNbt(stack.getOrCreateTag(), type, dataRoot);
    }

    /**
     * Loads a drive for a specific computer slot. If the same UUID is already actively
     * used by another drive (for example after copying an ItemStack in creative mode or
     * crafting), the data image is cloned to a fresh UUID so two physical drives never
     * share one mutable backing file.
     */
    public static VirtualFileSystem loadForOwner(ItemStack stack, ComponentType type, Path dataRoot,
                                                 Object owner, int slot) {
        return loadFromNbtInternal(stack.getOrCreateTag(), type, dataRoot, owner, slot);
    }

    public static VirtualFileSystem loadFromNbt(CompoundTag tag, ComponentType type, Path dataRoot) {
        return loadFromNbtInternal(tag, type, dataRoot, null, -1);
    }

    /** Releases ownership claims for one computer slot. */
    public static void releaseSlot(Object owner, int slot) {
        if (owner == null) {
            return;
        }
        ACTIVE_CLAIMS.entrySet().removeIf(entry -> {
            Claim claim = entry.getValue();
            return claim.owner() == owner && claim.slot() == slot;
        });
    }

    /** Releases all ownership claims held by one computer. */
    public static void releaseOwner(Object owner) {
        if (owner == null) {
            return;
        }
        ACTIVE_CLAIMS.entrySet().removeIf(entry -> entry.getValue().owner() == owner);
    }

    /** Visible for tests. */
    public static void clearClaims() {
        ACTIVE_CLAIMS.clear();
    }

    private static VirtualFileSystem loadFromNbtInternal(CompoundTag tag, ComponentType type, Path dataRoot,
                                                         Object owner, int slot) {
        if (type == null) {
            throw new IllegalArgumentException("Drive type is required");
        }
        if (dataRoot == null) {
            throw new IllegalArgumentException("A world wasm_data directory is required to load a drive");
        }
        UUID uuid;
        if (owner != null) {
            uuid = claimOrFork(tag, type, dataRoot, owner, slot);
        } else {
            uuid = ensureUuid(tag);
        }

        VirtualFileSystem filesystem;
        byte[] legacyBlob = readLegacyBlob(tag);
        if (legacyBlob != null) {
            filesystem = migrateLegacyBlob(tag, legacyBlob, type, dataRoot, uuid);
        } else {
            ImageLoad load = readImage(dataRoot, uuid, type);
            filesystem = load.filesystem();
            if (!load.existed()) {
                // Persist a freshly initialised image (for example BIOS firmware files)
                // immediately so the drive has backing storage from the first load.
                try {
                    writeImage(dataRoot, uuid, filesystem.serialize());
                } catch (IOException e) {
                    LOGGER.error("Failed to create initial drive image for UUID {} at {}", uuid, dataRoot, e);
                }
            }
        }
        writeMetadata(tag, uuid, type);
        return filesystem;
    }

    /** Result of migrating one legacy NBT blob: the filesystem plus whether it is safely persisted. */
    record MigrationResult(VirtualFileSystem filesystem, boolean persisted) {
    }

    private static VirtualFileSystem migrateLegacyBlob(CompoundTag tag, byte[] legacyBlob, ComponentType type,
                                                       Path dataRoot, UUID uuid) {
        MigrationResult result = migrateBlob(legacyBlob, type, dataRoot, uuid);
        if (result.persisted()) {
            tag.remove(TAG_FILESYSTEM);
        }
        return result.filesystem();
    }

    /**
     * Pure file-backend core of the NBT migration (visible for tests, which have no Minecraft
     * classpath): deserializes the legacy blob, atomically writes the {@code .wfs} image and
     * quarantines corrupt blobs instead of silently discarding them.
     */
    static MigrationResult migrateBlob(byte[] legacyBlob, ComponentType type, Path dataRoot, UUID uuid) {
        VirtualFileSystem filesystem;
        try {
            filesystem = VirtualFileSystem.deserialize(legacyBlob, MountedDrive.capacityFor(type));
        } catch (RuntimeException e) {
            Path quarantined = quarantineBytes(dataRoot, uuid, "legacy-nbt", legacyBlob);
            LOGGER.error("Corrupt legacy NBT drive image for UUID {} ({} bytes); quarantined to {}",
                    uuid, legacyBlob.length, quarantined, e);
            return new MigrationResult(freshFilesystem(type), quarantined != null);
        }

        try {
            writeImage(dataRoot, uuid, filesystem.serialize());
            LOGGER.info("Migrated legacy NBT drive image for UUID {} to {}", uuid, imagePath(dataRoot, uuid));
            return new MigrationResult(filesystem, true);
        } catch (IOException e) {
            // Keep the legacy blob in NBT so no data is lost when the world directory is
            // temporarily unavailable; a later successful save will complete the migration.
            LOGGER.error("Failed to migrate legacy NBT drive image for UUID {} to {}", uuid, dataRoot, e);
            return new MigrationResult(filesystem, false);
        }
    }

    /**
     * Saves the filesystem image to the world data directory and updates item metadata.
     *
     * @return {@code true} when the image was written successfully.
     */
    public static boolean save(ItemStack stack, VirtualFileSystem filesystem, Path dataRoot) {
        return saveToNbt(stack.getOrCreateTag(), filesystem, dataRoot);
    }

    public static boolean saveToNbt(CompoundTag tag, VirtualFileSystem filesystem, Path dataRoot) {
        if (filesystem == null || dataRoot == null) {
            return false;
        }
        UUID uuid = ensureUuid(tag);
        byte[] blob;
        synchronized (filesystem) {
            blob = filesystem.serialize();
            filesystem.clearDirty();
        }
        try {
            writeImage(dataRoot, uuid, blob);
        } catch (IOException | RuntimeException e) {
            filesystem.markDirty();
            LOGGER.error("Failed to save drive image for UUID {} under {}", uuid, dataRoot, e);
            return false;
        }
        tag.remove(TAG_FILESYSTEM);
        tag.putUUID(TAG_DRIVE_ID, uuid);
        tag.putInt(TAG_STORAGE_VERSION, STORAGE_VERSION);
        if (!tag.contains(TAG_DRIVE_TYPE, Tag.TAG_STRING)) {
            tag.putString(TAG_DRIVE_TYPE, "unknown");
        }
        return true;
    }

    /** Visible for tests: returns the UUID stored in the NBT tag, if any. */
    public static UUID storedUuid(CompoundTag tag) {
        if (tag == null) {
            return null;
        }
        if (tag.hasUUID(TAG_DRIVE_ID)) {
            return tag.getUUID(TAG_DRIVE_ID);
        }
        if (tag.contains(TAG_DRIVE_ID, Tag.TAG_STRING)) {
            try {
                return UUID.fromString(tag.getString(TAG_DRIVE_ID));
            } catch (IllegalArgumentException ignored) {
                return null;
            }
        }
        return null;
    }

    public static Path driveDirectory(Path dataRoot, UUID uuid) {
        return dataRoot.resolve(uuid.toString());
    }

    public static Path imagePath(Path dataRoot, UUID uuid) {
        return driveDirectory(dataRoot, uuid).resolve(IMAGE_FILE);
    }

    public static Path quarantineDirectory(Path dataRoot) {
        return dataRoot.resolve(QUARANTINE_DIRECTORY);
    }

    /**
     * Pure helper kept for compatibility with existing tests and legacy callers. New code
     * should use the file-backed {@link #load(ItemStack, ComponentType, Path)} methods.
     */
    public static VirtualFileSystem loadFromBlob(byte[] blob, ComponentType type) {
        int capacity = MountedDrive.capacityFor(type);
        if (blob != null) {
            try {
                return VirtualFileSystem.deserialize(blob, capacity);
            } catch (RuntimeException e) {
                LOGGER.error("Corrupt in-memory drive image; starting with a fresh {} drive", type.id(), e);
            }
        }
        return freshFilesystem(type);
    }

    /** Serializes a filesystem to raw blob bytes (legacy helper used by tests). */
    public static byte[] serializeForItem(VirtualFileSystem filesystem) {
        synchronized (filesystem) {
            byte[] blob = filesystem.serialize();
            filesystem.clearDirty();
            return blob;
        }
    }

    // ------------------------------------------------------------------
    // UUID / claims / metadata
    // ------------------------------------------------------------------

    private static UUID ensureUuid(CompoundTag tag) {
        UUID existing = storedUuid(tag);
        if (existing != null) {
            return existing;
        }
        UUID created = UUID.randomUUID();
        tag.putUUID(TAG_DRIVE_ID, created);
        return created;
    }

    private static void writeMetadata(CompoundTag tag, UUID uuid, ComponentType type) {
        tag.putUUID(TAG_DRIVE_ID, uuid);
        tag.putInt(TAG_STORAGE_VERSION, STORAGE_VERSION);
        tag.putString(TAG_DRIVE_TYPE, type.id());
    }

    private static UUID claimOrFork(CompoundTag tag, ComponentType type, Path dataRoot, Object owner, int slot) {
        UUID original = ensureUuid(tag);
        Claim wanted = new Claim(owner, slot);
        UUID candidate = original;
        while (true) {
            Claim existing = ACTIVE_CLAIMS.putIfAbsent(candidate, wanted);
            if (existing == null) {
                if (!candidate.equals(original)) {
                    copyDriveImage(dataRoot, original, candidate);
                    tag.putUUID(TAG_DRIVE_ID, candidate);
                    tag.putString(TAG_DRIVE_TYPE, type.id());
                    LOGGER.info("Duplicated drive UUID {} was cloned to {} for slot {}", original, candidate, slot);
                }
                return candidate;
            }
            if (existing.owner() == owner && existing.slot() == slot) {
                return candidate;
            }
            // Same UUID already mounted by another drive: clone data to a fresh UUID.
            candidate = UUID.randomUUID();
        }
    }

    private static void copyDriveImage(Path dataRoot, UUID source, UUID target) {
        Path sourceImage = imagePath(dataRoot, source);
        if (!Files.isRegularFile(sourceImage)) {
            return;
        }
        try {
            byte[] bytes = Files.readAllBytes(sourceImage);
            writeRawImage(dataRoot, target, bytes);
        } catch (IOException e) {
            LOGGER.error("Failed to clone drive image {} to {}", sourceImage, target, e);
        }
    }

    // ------------------------------------------------------------------
    // File backend
    // ------------------------------------------------------------------

    record ImageLoad(VirtualFileSystem filesystem, boolean existed) {
    }

    static ImageLoad readImage(Path dataRoot, UUID uuid, ComponentType type) {
        Path path = imagePath(dataRoot, uuid);
        if (!Files.exists(path)) {
            return new ImageLoad(freshFilesystem(type), false);
        }
        try {
            byte[] fileBytes = Files.readAllBytes(path);
            int version = imageVersion(fileBytes);
            byte[] blob = decodeImage(fileBytes);
            VirtualFileSystem filesystem = VirtualFileSystem.deserialize(blob, MountedDrive.capacityFor(type));
            if (version < STORAGE_VERSION) {
                // One-time migration: rewrite the legacy v1 image in the current format.
                // The in-memory filesystem is already usable either way; a failed rewrite
                // is retried on the next load/save and never loses data.
                try {
                    writeImage(dataRoot, uuid, filesystem.serialize());
                    LOGGER.info("Migrated drive image {} from format v{} to v{}", path, version, STORAGE_VERSION);
                } catch (IOException | RuntimeException e) {
                    LOGGER.error("Failed to rewrite migrated drive image {} as format v{}", path, STORAGE_VERSION, e);
                }
            }
            return new ImageLoad(filesystem, true);
        } catch (IOException | RuntimeException e) {
            Path quarantined = quarantineFile(dataRoot, uuid, path);
            LOGGER.error("Corrupt or unreadable drive image {}; quarantined to {} and starting with a fresh {} drive",
                    path, quarantined, type.id(), e);
            VirtualFileSystem fresh = freshFilesystem(type);
            try {
                writeImage(dataRoot, uuid, fresh.serialize());
            } catch (IOException writeError) {
                LOGGER.error("Failed to write fresh drive image after quarantine for UUID {}", uuid, writeError);
            }
            return new ImageLoad(fresh, true);
        }
    }

    static byte[] encodeImage(byte[] blob) {
        byte[] out = new byte[HEADER_BYTES + blob.length];
        ByteBuffer buffer = ByteBuffer.wrap(out);
        buffer.putInt(IMAGE_MAGIC);
        buffer.putInt(STORAGE_VERSION);
        buffer.put(blob);
        return out;
    }

    static byte[] decodeImage(byte[] fileBytes) {
        imageVersion(fileBytes);
        return Arrays.copyOfRange(fileBytes, HEADER_BYTES, fileBytes.length);
    }

    /**
     * Validates the image header and returns its format version. Both the current version
     * and the legacy v1 header are accepted so old images can be migrated on load.
     */
    static int imageVersion(byte[] fileBytes) {
        if (fileBytes == null || fileBytes.length < HEADER_BYTES) {
            throw new IllegalArgumentException("Drive image is truncated");
        }
        ByteBuffer buffer = ByteBuffer.wrap(fileBytes);
        int magic = buffer.getInt();
        if (magic != IMAGE_MAGIC) {
            throw new IllegalArgumentException("Unsupported drive image magic");
        }
        int version = buffer.getInt();
        if (version != STORAGE_VERSION && version != LEGACY_STORAGE_VERSION_1) {
            throw new IllegalArgumentException("Unsupported drive image version " + version);
        }
        return version;
    }

    private static void writeImage(Path dataRoot, UUID uuid, byte[] blob) throws IOException {
        writeRawImage(dataRoot, uuid, encodeImage(blob));
    }

    private static void writeRawImage(Path dataRoot, UUID uuid, byte[] fileBytes) throws IOException {
        Path directory = driveDirectory(dataRoot, uuid);
        Files.createDirectories(directory);
        Path target = directory.resolve(IMAGE_FILE);
        Path temp = Files.createTempFile(directory, TEMP_PREFIX, ".tmp");
        try {
            Files.write(temp, fileBytes, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static Path quarantineFile(Path dataRoot, UUID uuid, Path source) {
        try {
            Path quarantine = quarantineDirectory(dataRoot);
            Files.createDirectories(quarantine);
            String name = uuid + "-" + Instant.now().toEpochMilli() + "-" + IMAGE_FILE;
            Path target = quarantine.resolve(name);
            int suffix = 1;
            while (Files.exists(target)) {
                target = quarantine.resolve(uuid + "-" + Instant.now().toEpochMilli() + "-" + suffix++ + "-" + IMAGE_FILE);
            }
            try {
                Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException moveError) {
                Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                Files.deleteIfExists(source);
            }
            return target;
        } catch (IOException e) {
            LOGGER.error("Failed to quarantine corrupt drive image {}", source, e);
            return null;
        }
    }

    private static Path quarantineBytes(Path dataRoot, UUID uuid, String label, byte[] bytes) {
        try {
            Path quarantine = quarantineDirectory(dataRoot);
            Files.createDirectories(quarantine);
            Path target = quarantine.resolve(uuid + "-" + Instant.now().toEpochMilli() + "-" + label + ".bin");
            int suffix = 1;
            while (Files.exists(target)) {
                target = quarantine.resolve(uuid + "-" + Instant.now().toEpochMilli() + "-" + suffix++ + "-" + label + ".bin");
            }
            Files.write(target, bytes, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            return target;
        } catch (IOException e) {
            LOGGER.error("Failed to quarantine corrupt {} drive data for UUID {}", label, uuid, e);
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Legacy helpers used by migration and tests
    // ------------------------------------------------------------------

    private static byte[] readLegacyBlob(CompoundTag tag) {
        if (tag != null && tag.contains(TAG_FILESYSTEM, Tag.TAG_BYTE_ARRAY)) {
            return tag.getByteArray(TAG_FILESYSTEM);
        }
        return null;
    }

    private static VirtualFileSystem freshFilesystem(ComponentType type) {
        VirtualFileSystem filesystem = new VirtualFileSystem(MountedDrive.capacityFor(type));
        if (type == ComponentType.BIOS_FLASH_DRIVE) {
            initializeBiosFiles(filesystem);
        }
        return filesystem;
    }

    /** Preloads the BIOS flash drive with firmware files at the drive root. */
    private static void initializeBiosFiles(VirtualFileSystem filesystem) {
        byte[] core = Rom.core();
        if (core != null) {
            filesystem.writeFile("/core.wasm", core);
        }
        filesystem.writeFile("/version.txt",
                "OpenWASM BIOS v0.3\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        filesystem.writeFile("/README.txt", (
                "OpenWASM BIOS flash drive\n" +
                "This drive is required to boot the computer.\n" +
                "Boot binary: /core.wasm (BusyBox-style shell); a legacy /boot.wat is also honoured.\n" +
                "Files on this drive are mounted at /mnt/bios.\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        filesystem.clearDirty();
    }
}
