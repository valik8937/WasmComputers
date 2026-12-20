package com.example.wasmtest.computer;

import com.dylibso.chicory.wabt.Wat2Wasm;
import com.example.wasmtest.component.ComponentType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stage 1: binary filesystem images and format migration, descriptor ABI with fd cleanup
 * on cancellation, cwd normalization, sys_exec depth/generation sharing, sys_compile_wat,
 * content-based launching, and shell program resolution (./ and bin search).
 */
class Stage1Test {
    private static final HardwareInfo FULL_HARDWARE = new HardwareInfo(1, 1, 1, 1, 0, 1, 1);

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

    private static String printProgram(String marker) {
        int len = marker.getBytes(StandardCharsets.UTF_8).length;
        return "(module (import \"env\" \"print\" (func $print (param i32 i32)))"
                + " (memory (export \"memory\") 1)"
                + " (data (i32.const 0) \"" + marker.replace("\n", "\\n") + "\")"
                + " (func (export \"run\") (call $print (i32.const 0) (i32.const " + len + "))))";
    }

    private static String runWat(String name, String wat, ComputerFilesystem filesystem) {
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute(name,
                wat.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append);
        assertTrue(result.ok(), "program failed: " + result.error());
        return out.toString();
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + needle.length())) {
            count++;
        }
        return count;
    }

    // ------------------------------------------------------------------
    // Binary filesystem content + .wfs format migration
    // ------------------------------------------------------------------

    @Test
    void binaryFilesRoundtripAndEditorDetection() {
        byte[] wasmLike = new byte[]{0, 'a', 's', 'm', 0, 1, 0, (byte) 0xFF, 0, 42};
        VirtualFileSystem fs = new VirtualFileSystem(VirtualFileSystem.SSD_CAPACITY);
        assertNull(fs.writeFile("/prog.wasm", wasmLike));
        assertNull(fs.writeFile("/blob.bin", new byte[]{1, 0, 2, 0, 3}));
        assertNull(fs.writeFile("/notes.txt", "plain text\n".getBytes(StandardCharsets.UTF_8)));

        VirtualFileSystem restored = VirtualFileSystem.deserialize(
                fs.serialize(), VirtualFileSystem.SSD_CAPACITY);
        assertArrayEquals(wasmLike, restored.readFile("/prog.wasm"));
        assertArrayEquals(new byte[]{1, 0, 2, 0, 3}, restored.readFile("/blob.bin"));
        assertEquals("plain text\n", new String(restored.readFile("/notes.txt"), StandardCharsets.UTF_8));

        assertTrue(EditorLimits.hasWasmMagic(wasmLike));
        assertTrue(EditorLimits.isBinary(wasmLike), "\\0asm magic must be treated as binary");
        assertTrue(EditorLimits.isBinary(new byte[]{1, 0, 2}), "NUL bytes must be treated as binary");
        assertFalse(EditorLimits.isBinary("hello\n".getBytes(StandardCharsets.UTF_8)));
        assertFalse(EditorLimits.isBinary(new byte[0]));

        assertEquals("00 0a ff", EditorLimits.hexPreview(new byte[]{0, 10, (byte) 0xFF}, 16));
        String info = EditorLimits.binaryInfo(wasmLike);
        assertTrue(info.contains("10"), info);
        assertTrue(info.contains("00 61 73 6d 00 01 00"), info);
    }

    @Test
    void legacyV1ImageMigratesToV2OnLoad(@TempDir Path dataRoot) throws Exception {
        VirtualFileSystem source = new VirtualFileSystem(VirtualFileSystem.SSD_CAPACITY);
        byte[] payload = new byte[]{0, 'a', 's', 'm', 0, 9, 9};
        source.writeFile("/a.bin", payload);
        byte[] blob = DriveStorage.serializeForItem(source);

        // Hand-craft a legacy v1 header (magic "WDS1" + version 1) around the same blob.
        byte[] v1 = new byte[8 + blob.length];
        ByteBuffer.wrap(v1).putInt(0x57445331).putInt(1);
        System.arraycopy(blob, 0, v1, 8, blob.length);

        UUID uuid = UUID.randomUUID();
        Files.createDirectories(DriveStorage.driveDirectory(dataRoot, uuid));
        Files.write(DriveStorage.imagePath(dataRoot, uuid), v1);
        assertEquals(1, DriveStorage.imageVersion(v1));

        DriveStorage.ImageLoad load = DriveStorage.readImage(dataRoot, uuid, ComponentType.SSD);
        assertArrayEquals(payload, load.filesystem().readFile("/a.bin"));

        byte[] rewritten = Files.readAllBytes(DriveStorage.imagePath(dataRoot, uuid));
        assertEquals(DriveStorage.STORAGE_VERSION, DriveStorage.imageVersion(rewritten),
                "loading a v1 image must rewrite it in the current format");
        VirtualFileSystem again = VirtualFileSystem.deserialize(
                DriveStorage.decodeImage(rewritten), VirtualFileSystem.SSD_CAPACITY);
        assertArrayEquals(payload, again.readFile("/a.bin"));
    }

    // ------------------------------------------------------------------
    // Descriptor ABI
    // ------------------------------------------------------------------

    @Test
    void fdReadWriteSeekClose() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        String wat = """
                (module
                  (import "env" "print" (func $print (param i32 i32)))
                  (import "env" "fs_open" (func $open (param i32 i32 i32) (result i32)))
                  (import "env" "fd_write" (func $write (param i32 i32 i32) (result i32)))
                  (import "env" "fd_read" (func $read (param i32 i32 i32) (result i32)))
                  (import "env" "fs_seek" (func $seek (param i32 i32 i32) (result i32)))
                  (import "env" "fd_close" (func $close (param i32) (result i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "data.bin")
                  (data (i32.const 32) "hello")
                  (data (i32.const 64) "!")
                  (data (i32.const 200) "closed\\n")
                  (data (i32.const 220) "FAIL\\n")
                  (func (export "run")
                    (local $fd i32) (local $n i32)
                    (local.set $fd (call $open (i32.const 0) (i32.const 8) (i32.const 15)))
                    (drop (call $write (local.get $fd) (i32.const 32) (i32.const 5)))
                    (drop (call $seek (local.get $fd) (i32.const 0) (i32.const 0)))
                    (local.set $n (call $read (local.get $fd) (i32.const 128) (i32.const 16)))
                    (call $print (i32.const 128) (local.get $n))
                    (drop (call $seek (local.get $fd) (i32.const 0) (i32.const 2)))
                    (drop (call $write (local.get $fd) (i32.const 64) (i32.const 1)))
                    (drop (call $close (local.get $fd)))
                    (if (i32.eq (call $read (local.get $fd) (i32.const 128) (i32.const 4)) (i32.const -1))
                      (then (call $print (i32.const 200) (i32.const 7)))
                      (else (call $print (i32.const 220) (i32.const 5))))))
                """;
        String output = runWat("fd.wat", wat, filesystem);
        assertEquals("helloclosed\n", output);
        assertArrayEquals("hello!".getBytes(StandardCharsets.UTF_8),
                filesystem.readFile("/mnt/ssd/data.bin"));
    }

    @Test
    void fdTableCloseAllBlocksFurtherIo() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        FdTable table = new FdTable(filesystem);
        int fd = table.open("direct.bin", FdTable.OPEN_READ | FdTable.OPEN_WRITE | FdTable.OPEN_CREATE);
        assertTrue(fd >= 0);
        assertEquals(5, table.write(fd, "abcde".getBytes(StandardCharsets.UTF_8)));
        assertEquals(0, table.seek(fd, 0, FdTable.SEEK_SET));
        assertArrayEquals("ab".getBytes(StandardCharsets.UTF_8), table.read(fd, 2));

        table.closeAll();
        assertEquals(0, table.size());
        assertTrue(table.isClosed());
        assertNull(table.read(fd, 1));
        assertEquals(-1, table.write(fd, new byte[]{1}));
        assertEquals(-1, table.open("other.bin", FdTable.OPEN_READ | FdTable.OPEN_CREATE));
        assertArrayEquals("abcde".getBytes(StandardCharsets.UTF_8),
                filesystem.readFile("/mnt/ssd/direct.bin"));
    }

    @Test
    void cancelDuringSleepStopsRunAndFlushesFdWrites() throws Exception {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        String wat = """
                (module
                  (import "env" "fs_open" (func $open (param i32 i32 i32) (result i32)))
                  (import "env" "fd_write" (func $write (param i32 i32 i32) (result i32)))
                  (import "env" "sleep_ms" (func $sleep (param i32) (result i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "started.txt")
                  (data (i32.const 32) "x")
                  (func (export "run")
                    (local $fd i32)
                    (local.set $fd (call $open (i32.const 0) (i32.const 11) (i32.const 14)))
                    (drop (call $write (local.get $fd) (i32.const 32) (i32.const 1)))
                    (block $done
                      (loop $l
                        (drop (call $sleep (i32.const 50)))
                        (br $l)))))
                """;
        RunGuard guard = new RunGuard();
        AtomicReference<ComputerRuntime.RunResult> result = new AtomicReference<>();
        Thread worker = new Thread(() -> result.set(ComputerRuntime.execute("sleeper.wat",
                wat.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, text -> {
                }, ComputerRuntime.ExecutionLimits.defaults(), guard)), "stage1-cancel-test");
        worker.setDaemon(true);
        worker.start();

        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline
                && filesystem.size("/mnt/ssd/started.txt") != 1) {
            Thread.sleep(10L);
        }
        assertEquals(1, filesystem.size("/mnt/ssd/started.txt"), "fd write must be flushed immediately");
        guard.cancel();
        worker.join(5000L);
        assertFalse(worker.isAlive(), "sleep_ms must wake up when the run is cancelled");
        assertNotNull(result.get());
        assertTrue(result.get().interrupted(), "expected interrupted result, got " + result.get());
    }

    // ------------------------------------------------------------------
    // cwd / clock / sleep
    // ------------------------------------------------------------------

    @Test
    void cwdSetGetNormalizesAndCannotEscapeRoot() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        assertNull(filesystem.mkdir("/mnt/ssd/a/b", true));
        String wat = """
                (module
                  (import "env" "print" (func $print (param i32 i32)))
                  (import "env" "cwd_set" (func $set (param i32 i32) (result i32)))
                  (import "env" "cwd_get" (func $get (param i32 i32) (result i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "/mnt/ssd/a/b")
                  (data (i32.const 32) "..")
                  (data (i32.const 64) "../../..")
                  (data (i32.const 96) "ERR\\n")
                  (data (i32.const 128) "/mnt/ssd/nope")
                  (data (i32.const 200) "\\n")
                  (func (export "run")
                    (local $n i32)
                    (drop (call $set (i32.const 0) (i32.const 12)))
                    (drop (call $set (i32.const 32) (i32.const 2)))
                    (local.set $n (call $get (i32.const 256) (i32.const 64)))
                    (call $print (i32.const 256) (local.get $n))
                    (call $print (i32.const 200) (i32.const 1))
                    (drop (call $set (i32.const 64) (i32.const 8)))
                    (local.set $n (call $get (i32.const 256) (i32.const 64)))
                    (call $print (i32.const 256) (local.get $n))
                    (call $print (i32.const 200) (i32.const 1))
                    (if (i32.eq (call $set (i32.const 128) (i32.const 12)) (i32.const -1))
                      (then (call $print (i32.const 96) (i32.const 4))))))
                """;
        String output = runWat("cwd.wat", wat, filesystem);
        assertEquals("/mnt/ssd/a\n/\nERR\n", output);
        assertEquals("/", filesystem.cwd());
    }

    @Test
    void clockAndSleepBasics() {
        String wat = """
                (module
                  (import "env" "print" (func $print (param i32 i32)))
                  (import "env" "clock_ms" (func $clock (result i64)))
                  (import "env" "sleep_ms" (func $sleep (param i32) (result i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "T\\n")
                  (data (i32.const 32) "S\\n")
                  (func (export "run")
                    (if (i64.gt_s (call $clock) (i64.const 0))
                      (then (call $print (i32.const 0) (i32.const 2))))
                    (if (i32.eq (call $sleep (i32.const 1)) (i32.const 0))
                      (then (call $print (i32.const 32) (i32.const 2))))))
                """;
        assertEquals("T\nS\n", runWat("clock.wat", wat, filesystemWith(ComponentType.SSD)));
    }

    // ------------------------------------------------------------------
    // sys_exec
    // ------------------------------------------------------------------

    private static final String SELF_EXEC_WAT = """
            (module
              (import "env" "print" (func $print (param i32 i32)))
              (import "env" "sys_exec" (func $exec (param i32 i32 i32 i32) (result i32)))
              (memory (export "memory") 1)
              (data (i32.const 0) "self.wat")
              (data (i32.const 32) "LIMIT\\n")
              (data (i32.const 64) "OK\\n")
              (func (export "run")
                (local $r i32)
                (local.set $r (call $exec (i32.const 0) (i32.const 8) (i32.const 0) (i32.const 0)))
                (if (i32.eq (local.get $r) (i32.const -1))
                  (then (call $print (i32.const 32) (i32.const 6)))
                  (else (call $print (i32.const 64) (i32.const 3))))))
            """;

    @Test
    void sysExecDepthLimitStopsRecursion() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        assertNull(filesystem.writeFile("/mnt/ssd/self.wat",
                SELF_EXEC_WAT.getBytes(StandardCharsets.UTF_8)));
        String output = runWat("self.wat", SELF_EXEC_WAT, filesystem);
        assertTrue(output.startsWith("LIMIT\n"), output);
        assertEquals(4, occurrences(output, "OK\n"),
                "depths 0..3 exec normally, depth 4 hits the cap: " + output);
    }

    @Test
    void sysExecSharesGenerationWithChild() throws Exception {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        String child = """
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
        assertNull(filesystem.writeFile("/mnt/ssd/child.wat", child.getBytes(StandardCharsets.UTF_8)));
        String parent = """
                (module
                  (import "env" "print" (func $print (param i32 i32)))
                  (import "env" "sys_exec" (func $exec (param i32 i32 i32 i32) (result i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "child.wat")
                  (data (i32.const 32) "DONE\\n")
                  (func (export "run")
                    (drop (call $exec (i32.const 0) (i32.const 9) (i32.const 0) (i32.const 0)))
                    (call $print (i32.const 32) (i32.const 5))))
                """;
        AtomicInteger generation = new AtomicInteger(1);
        RunGuard guard = new RunGuard(1, generation::get);
        CountDownLatch childPrinted = new CountDownLatch(1);
        AtomicReference<ComputerRuntime.RunResult> result = new AtomicReference<>();
        StringBuilder out = new StringBuilder();
        Thread worker = new Thread(() -> result.set(ComputerRuntime.execute("parent.wat",
                parent.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, text -> {
                    synchronized (out) {
                        out.append(text);
                    }
                    childPrinted.countDown();
                }, ComputerRuntime.ExecutionLimits.defaults(), guard)), "stage1-exec-test");
        worker.setDaemon(true);
        worker.start();
        assertTrue(childPrinted.await(5, TimeUnit.SECONDS), "child program never ran");
        generation.set(2);
        worker.join(5000L);
        assertFalse(worker.isAlive(), "parent kept running after the shared generation moved on");
        assertNotNull(result.get());
        assertTrue(result.get().interrupted(), "expected interrupted result, got " + result.get());
        synchronized (out) {
            assertFalse(out.toString().contains("DONE"), "cancelled parent must not continue: " + out);
        }
    }

    @Test
    void sysExecMissingProgramReturnsError() {
        String wat = """
                (module
                  (import "env" "print" (func $print (param i32 i32)))
                  (import "env" "sys_exec" (func $exec (param i32 i32 i32 i32) (result i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "nope.wat")
                  (data (i32.const 32) "NF\\n")
                  (data (i32.const 64) "OK\\n")
                  (func (export "run")
                    (if (i32.eq (call $exec (i32.const 0) (i32.const 8) (i32.const 0) (i32.const 0)) (i32.const -1))
                      (then (call $print (i32.const 32) (i32.const 3)))
                      (else (call $print (i32.const 64) (i32.const 3))))))
                """;
        assertEquals("NF\n", runWat("exec.wat", wat, filesystemWith(ComponentType.SSD)));
    }

    // ------------------------------------------------------------------
    // sys_compile_wat + content-based launch
    // ------------------------------------------------------------------

    @Test
    void sysCompileWatValidModuleAndSyntaxError() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        assertNull(filesystem.writeFile("/mnt/ssd/in.wat",
                printProgram("compiled\n").getBytes(StandardCharsets.UTF_8)));
        assertNull(filesystem.writeFile("/mnt/ssd/bad.wat",
                "(module (func (export \"run\") (call $missing)))".getBytes(StandardCharsets.UTF_8)));

        String wat = """
                (module
                  (import "env" "print" (func $print (param i32 i32)))
                  (import "env" "sys_compile_wat" (func $compile (param i32 i32 i32 i32 i32 i32) (result i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "in.wat")
                  (data (i32.const 32) "out.wasm")
                  (data (i32.const 64) "bad.wat")
                  (data (i32.const 96) "bad.wasm")
                  (data (i32.const 512) "E")
                  (data (i32.const 544) "OK\\n")
                  (data (i32.const 576) "BAD\\n")
                  (func (export "run")
                    (local $r i32)
                    (local.set $r (call $compile (i32.const 0) (i32.const 6) (i32.const 32) (i32.const 8) (i32.const 256) (i32.const 128)))
                    (if (i32.eq (local.get $r) (i32.const 0))
                      (then (call $print (i32.const 544) (i32.const 3)))
                      (else (call $print (i32.const 576) (i32.const 4))))
                    (local.set $r (call $compile (i32.const 64) (i32.const 7) (i32.const 96) (i32.const 8) (i32.const 256) (i32.const 128)))
                    (if (i32.eq (local.get $r) (i32.const -2))
                      (then
                        (call $print (i32.const 512) (i32.const 1))
                        (call $print (i32.const 256) (i32.const 64)))
                      (else (call $print (i32.const 576) (i32.const 4))))))
                """;
        String output = runWat("compile.wat", wat, filesystem);
        assertTrue(output.contains("OK\n"), output);
        assertTrue(output.contains("E"), output);
        int eIndex = output.indexOf('E');
        String errText = output.substring(eIndex + 1).replace("\0", "").trim();
        assertFalse(errText.isEmpty(), "parser error text must be written to the guest buffer");

        byte[] compiled = filesystem.readFile("/mnt/ssd/out.wasm");
        assertNotNull(compiled);
        assertTrue(EditorLimits.hasWasmMagic(compiled), "compiled output must be a binary module");
        assertFalse(filesystem.exists("/mnt/ssd/bad.wasm"), "failed compile must not create output");

        // The compiled binary runs by content even under a misleading name.
        StringBuilder rerun = new StringBuilder();
        ComputerRuntime.RunResult rerunResult = ComputerRuntime.execute("out.txt", compiled,
                List.of(), filesystem, rerun::append);
        assertTrue(rerunResult.ok(), rerunResult.error());
        assertEquals("compiled\n", rerun.toString());
    }

    @Test
    void launchByContentNotExtension() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);

        StringBuilder textOut = new StringBuilder();
        ComputerRuntime.RunResult textResult = ComputerRuntime.execute("no-extension",
                printProgram("text-ok\n").getBytes(StandardCharsets.UTF_8), List.of(), filesystem, textOut::append);
        assertTrue(textResult.ok(), textResult.error());
        assertEquals("text-ok\n", textOut.toString());

        byte[] binary = Wat2Wasm.parse(printProgram("binary-ok\n"));
        assertTrue(EditorLimits.hasWasmMagic(binary));
        StringBuilder binaryOut = new StringBuilder();
        ComputerRuntime.RunResult binaryResult = ComputerRuntime.execute("misleading.wat", binary,
                List.of(), filesystem, binaryOut::append);
        assertTrue(binaryResult.ok(), binaryResult.error());
        assertEquals("binary-ok\n", binaryOut.toString());
    }

    // ------------------------------------------------------------------
    // Shell resolution
    // ------------------------------------------------------------------

    @Test
    void shellResolvesSlashCommandsAndBinSearch() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD, ComponentType.FLASH_DRIVE);
        assertNull(filesystem.mkdir("/mnt/ssd/bin", true));
        assertNull(filesystem.mkdir("/mnt/flash/bin", true));
        assertNull(filesystem.mkdir("/mnt/ssd/sub", true));
        assertNull(filesystem.writeFile("/mnt/ssd/bin/ext.wat",
                printProgram("ext\n").getBytes(StandardCharsets.UTF_8)));
        assertNull(filesystem.writeFile("/mnt/ssd/local.wat",
                printProgram("local\n").getBytes(StandardCharsets.UTF_8)));
        assertNull(filesystem.writeFile("/mnt/ssd/sub/down.wat",
                printProgram("down\n").getBytes(StandardCharsets.UTF_8)));
        assertNull(filesystem.writeFile("/mnt/flash/bin/usb.wat",
                printProgram("usb\n").getBytes(StandardCharsets.UTF_8)));
        assertNull(filesystem.writeFile("/mnt/ssd/bin/echo.wat",
                printProgram("WRONG\n").getBytes(StandardCharsets.UTF_8)));

        // Bare name: builtin check first, then /mnt/ssd/bin.
        Shell.Outcome bare = Shell.execute("ext", FULL_HARDWARE, filesystem, new TerminalBuffer());
        assertEquals(Shell.Kind.RUN, bare.kind());
        assertEquals("/mnt/ssd/bin/ext.wat", bare.name());
        StringBuilder bareOut = new StringBuilder();
        assertTrue(ComputerRuntime.execute(bare.name(), bare.code(), bare.args(), filesystem, bareOut::append).ok());
        assertEquals("ext\n", bareOut.toString());

        // `run <name>` uses the same bin search.
        Shell.Outcome viaRun = Shell.execute("run ext", FULL_HARDWARE, filesystem, new TerminalBuffer());
        assertEquals(Shell.Kind.RUN, viaRun.kind());
        assertEquals("/mnt/ssd/bin/ext.wat", viaRun.name());

        // USB flash bin is searched after the SSD bin.
        Shell.Outcome usb = Shell.execute("usb", FULL_HARDWARE, filesystem, new TerminalBuffer());
        assertEquals(Shell.Kind.RUN, usb.kind());
        assertEquals("/mnt/flash/bin/usb.wat", usb.name());

        // Slash commands resolve against cwd and run directly.
        Shell.Outcome dotSlash = Shell.execute("./local.wat", FULL_HARDWARE, filesystem, new TerminalBuffer());
        assertEquals(Shell.Kind.RUN, dotSlash.kind());
        assertEquals("/mnt/ssd/local.wat", dotSlash.name());

        assertNull(filesystem.changeCwd("/mnt/ssd/sub"));
        Shell.Outcome dotDot = Shell.execute("../local.wat", FULL_HARDWARE, filesystem, new TerminalBuffer());
        assertEquals(Shell.Kind.RUN, dotDot.kind());
        assertEquals("/mnt/ssd/local.wat", dotDot.name());
        Shell.Outcome down = Shell.execute("./down.wat", FULL_HARDWARE, filesystem, new TerminalBuffer());
        assertEquals(Shell.Kind.RUN, down.kind());
        assertEquals("/mnt/ssd/sub/down.wat", down.name());

        Shell.Outcome absolute = Shell.execute("/mnt/ssd/bin/ext.wat", FULL_HARDWARE, filesystem, new TerminalBuffer());
        assertEquals(Shell.Kind.RUN, absolute.kind());

        // Builtins win over a same-named program in /mnt/ssd/bin.
        TerminalBuffer terminal = new TerminalBuffer();
        Shell.Outcome echo = Shell.execute("echo hi", FULL_HARDWARE, filesystem, terminal);
        assertEquals(Shell.Kind.HANDLED, echo.kind());
        assertTrue(terminal.lines().stream().anyMatch(l -> l.equals("hi")), terminal.lines().toString());

        // Unknown bare names still report an unknown command.
        TerminalBuffer unknownTerminal = new TerminalBuffer();
        Shell.Outcome unknown = Shell.execute("nope-cmd", FULL_HARDWARE, filesystem, unknownTerminal);
        assertEquals(Shell.Kind.HANDLED, unknown.kind());
        assertTrue(unknownTerminal.lines().stream().anyMatch(l -> l.contains("nope-cmd")),
                unknownTerminal.lines().toString());
    }
}
