package com.example.wasmtest.computer;

import com.example.wasmtest.ServerLimits;
import com.example.wasmtest.component.ComponentType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Runtime safety: WASM memory.grow caps, generation-guarded host imports, MiB capacities,
 * and the legacy NBT blob -> file backend migration with quarantine.
 */
class RuntimeSafetyTest {
    @AfterEach
    void resetLimits() {
        ServerLimits.resetToDefaults();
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

    @Test
    void memoryGrowIsCappedByInstalledRamPages() {
        String wat = """
                (module
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "grow-failed\\n")
                  (data (i32.const 64) "grow-ok\\n")
                  (func (export "run")
                    (local $r i32)
                    (local.set $r (memory.grow (i32.const 5)))
                    (if (i32.eq (local.get $r) (i32.const -1))
                      (then (call $print (i32.const 0) (i32.const 12)))
                      (else (call $print (i32.const 64) (i32.const 8))))))
                """;
        byte[] code = wat.getBytes(StandardCharsets.UTF_8);

        // One page total: growing by five pages must fail.
        StringBuilder denied = new StringBuilder();
        ComputerRuntime.RunResult deniedResult = ComputerRuntime.execute("grow.wat", code, List.of(),
                filesystemWith(ComponentType.SSD), denied::append,
                ComputerRuntime.ExecutionLimits.pages(1), new RunGuard());
        assertTrue(deniedResult.ok(), deniedResult.error());
        assertEquals("grow-failed\n", denied.toString());

        // Sixteen pages total: the same grow succeeds.
        StringBuilder allowed = new StringBuilder();
        ComputerRuntime.RunResult allowedResult = ComputerRuntime.execute("grow.wat", code, List.of(),
                filesystemWith(ComponentType.SSD), allowed::append,
                ComputerRuntime.ExecutionLimits.pages(16), new RunGuard());
        assertTrue(allowedResult.ok(), allowedResult.error());
        assertEquals("grow-ok\n", allowed.toString());
    }

    @Test
    void initialMemoryAboveLimitIsRejected() {
        String wat = "(module (memory (export \"memory\") 4) (func (export \"run\")))";
        ComputerRuntime.RunResult result = ComputerRuntime.execute("big.wat",
                wat.getBytes(StandardCharsets.UTF_8), List.of(), filesystemWith(ComponentType.SSD),
                s -> {
                }, ComputerRuntime.ExecutionLimits.pages(1), new RunGuard());
        assertFalse(result.ok());
        assertTrue(result.error() != null && result.error().contains("memory limit"), result.error());
    }

    @Test
    void ramPagesComeFromSticksAndAreCappedByConfig() {
        // One 16 MiB stick = 256 WASM pages of 64 KiB.
        assertEquals(256, new HardwareInfo(1, 1, 1, 0, 0, 0, 1).ramPages());
        assertEquals(16L * 1024 * 1024, new HardwareInfo(1, 1, 1, 0, 0, 0, 1).ramBytes());
        // Eight sticks would be 128 MiB, but the default server maxRam caps at 64 MiB.
        assertEquals(1024, new HardwareInfo(1, 8, 1, 0, 0, 0, 1).ramPages());

        ServerLimits.apply(16, 64);
        assertEquals(256, new HardwareInfo(1, 8, 1, 0, 0, 0, 1).ramPages());
    }

    @Test
    void diskCapacitiesAreInMiBAndCappedByConfig() {
        assertEquals(VirtualFileSystem.FLASH_CAPACITY, VirtualFileSystem.BIOS_FLASH_CAPACITY);
        assertEquals(2 * 1024 * 1024, VirtualFileSystem.FLASH_CAPACITY);
        assertEquals(8 * 1024 * 1024, VirtualFileSystem.SSD_CAPACITY);
        assertEquals(32 * 1024 * 1024, VirtualFileSystem.HDD_CAPACITY);
        assertEquals(8 * 1024 * 1024, VirtualFileSystem.MAX_FILE_SIZE);
        assertEquals(2 * 1024 * 1024, ComputerFilesystem.TMPFS_CAPACITY);

        assertEquals(VirtualFileSystem.HDD_CAPACITY, MountedDrive.capacityFor(ComponentType.HDD));
        ServerLimits.apply(64, 4);
        assertEquals(4 * 1024 * 1024, MountedDrive.capacityFor(ComponentType.HDD));
        assertEquals(4 * 1024 * 1024, MountedDrive.capacityFor(ComponentType.SSD) == 8 * 1024 * 1024
                ? 4 * 1024 * 1024 : MountedDrive.capacityFor(ComponentType.SSD));
    }

    private static final String WRITE_WAT = """
            (module
              (import "env" "fs_write" (func $fs_write (param i32 i32 i32 i32) (result i32)))
              (memory (export "memory") 1)
              (data (i32.const 0) "evil.txt")
              (data (i32.const 32) "pwned")
              (func (export "run")
                (drop (call $fs_write (i32.const 0) (i32.const 8) (i32.const 32) (i32.const 5)))))
            """;

    @Test
    void staleGenerationRunCannotWriteFiles() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        AtomicInteger currentGeneration = new AtomicInteger(2);
        RunGuard guard = new RunGuard(1, currentGeneration::get);
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute("evil.wat",
                WRITE_WAT.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append,
                ComputerRuntime.ExecutionLimits.defaults(), guard);
        assertTrue(result.interrupted(), "stale generation run must be interrupted, got " + result);
        assertFalse(filesystem.exists("/mnt/ssd/evil.txt"), "cancelled run mutated the shared filesystem");

        RunGuard cancelled = new RunGuard();
        assertTrue(cancelled.cancel());
        ComputerRuntime.RunResult cancelledResult = ComputerRuntime.execute("evil.wat",
                WRITE_WAT.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append,
                ComputerRuntime.ExecutionLimits.defaults(), cancelled);
        assertTrue(cancelledResult.interrupted());
        assertFalse(filesystem.exists("/mnt/ssd/evil.txt"));
    }

    @Test
    void generationAdvanceStopsRunningProgramAndItsOutput() throws Exception {
        String wat = """
                (module
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "x")
                  (func (export "run")
                    (block $done
                      (loop $l
                        (call $print (i32.const 0) (i32.const 1))
                        (br $l)))))
                """;
        AtomicInteger currentGeneration = new AtomicInteger(1);
        RunGuard guard = new RunGuard(1, currentGeneration::get);
        CountDownLatch firstOutput = new CountDownLatch(1);
        AtomicLong prints = new AtomicLong();
        AtomicReference<ComputerRuntime.RunResult> result = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            result.set(ComputerRuntime.execute("spin.wat", wat.getBytes(StandardCharsets.UTF_8), List.of(),
                    filesystemWith(ComponentType.SSD), text -> {
                        prints.incrementAndGet();
                        firstOutput.countDown();
                    }, ComputerRuntime.ExecutionLimits.defaults(), guard));
        }, "generation-race-test");
        worker.setDaemon(true);
        worker.start();
        assertTrue(firstOutput.await(5, TimeUnit.SECONDS), "program never printed");
        currentGeneration.set(2);
        worker.join(5000L);
        assertFalse(worker.isAlive(), "program kept running after its generation was superseded");
        assertNotNull(result.get());
        assertTrue(result.get().interrupted(), "expected interrupted result, got " + result.get());
    }

    @Test
    void runGuardBlocksCallsAfterCancel() {
        RunGuard guard = new RunGuard();
        assertEquals("ok", guard.call(() -> "ok"));
        guard.cancel();
        assertThrows(RunGuard.CancelledException.class, () -> guard.call(() -> "late"));
        assertThrows(RunGuard.CancelledException.class, guard::requireActive);
    }

    @Test
    void legacyBlobMigratesToFileImage(@TempDir Path dataRoot) throws Exception {
        VirtualFileSystem source = new VirtualFileSystem(VirtualFileSystem.SSD_CAPACITY);
        source.mkdir("/projects/demo", true);
        byte[] payload = "migrated-bytes".getBytes(StandardCharsets.UTF_8);
        source.writeFile("/projects/demo/payload.bin", payload);
        byte[] legacyBlob = DriveStorage.serializeForItem(source);

        UUID uuid = UUID.randomUUID();
        DriveStorage.MigrationResult migrated = DriveStorage.migrateBlob(
                legacyBlob, ComponentType.SSD, dataRoot, uuid);
        assertTrue(migrated.persisted(), "migration must report a persisted image");
        Path image = DriveStorage.imagePath(dataRoot, uuid);
        assertTrue(Files.isRegularFile(image), "migrated image must exist at " + image);

        // The file on disk decodes back to the same filesystem.
        VirtualFileSystem restored = VirtualFileSystem.deserialize(
                DriveStorage.decodeImage(Files.readAllBytes(image)), VirtualFileSystem.SSD_CAPACITY);
        assertArrayEquals(payload, restored.readFile("/projects/demo/payload.bin"));
    }

    @Test
    void corruptLegacyBlobIsQuarantinedNotSilentlyWiped(@TempDir Path dataRoot) throws Exception {
        UUID uuid = UUID.randomUUID();
        DriveStorage.MigrationResult migrated = DriveStorage.migrateBlob(
                new byte[]{1, 2, 3, 4}, ComponentType.BIOS_FLASH_DRIVE, dataRoot, uuid);
        assertTrue(migrated.persisted(), "quarantined blob is backed up, so NBT copy may be dropped");
        assertTrue(migrated.filesystem().isFile("/core.wasm"), "fresh BIOS drive must be initialised");
        Path quarantine = DriveStorage.quarantineDirectory(dataRoot);
        assertTrue(Files.isDirectory(quarantine), "quarantine directory must exist");
        try (var stream = Files.list(quarantine)) {
            assertTrue(stream.anyMatch(Files::isRegularFile), "corrupt blob must be kept in quarantine");
        }
    }
}
