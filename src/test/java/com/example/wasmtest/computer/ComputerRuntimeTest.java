package com.example.wasmtest.computer;

import com.example.wasmtest.component.ComponentType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ComputerRuntimeTest {
    private static final HardwareInfo FULL_HARDWARE = new HardwareInfo(1, 1, 1, 1, 1, 1, 1);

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

    private static String runRom(String name, List<String> extraArgs, ComputerFilesystem filesystem) {
        byte[] code = Rom.read(name);
        assertNotNull(code, "missing ROM program " + name);
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute(name, code, extraArgs, filesystem, out::append);
        assertTrue(result.ok(), "program failed: " + result.error());
        return out.toString();
    }

    private static String readText(VirtualFileSystem filesystem, String path) {
        byte[] data = filesystem.readFile(path);
        assertNotNull(data, "missing file " + path);
        return new String(data, StandardCharsets.UTF_8);
    }

    @Test
    void runsHelloFromRom() {
        String output = runRom("hello.wat", List.of(), filesystemWith(ComponentType.SSD));
        assertTrue(output.contains("Hello from WebAssembly!"), output);
    }

    @Test
    void passesArgumentsToProgram() {
        String output = runRom("echo.wat", List.of("echo.wat", "hello", "world"), filesystemWith(ComponentType.SSD));
        assertEquals("hello world\n", output);
    }

    @Test
    void runsFibAndPrimes() {
        String fib = runRom("fib.wat", List.of(), filesystemWith(ComponentType.SSD));
        assertTrue(fib.contains("0 1 1 2 3 5 8 13 21 34 55 89"), fib);

        String primes = runRom("primes.wat", List.of(), filesystemWith(ComponentType.SSD));
        assertTrue(primes.startsWith("Primes below 60:"), primes);
        assertTrue(primes.contains("2 3 5 7 11 13 17 19 23 29 31 37 41 43 47 53 59"), primes);
    }

    @Test
    void bootProgramRuns() {
        String output = runRom("boot.wat", List.of(), filesystemWith(ComponentType.BIOS_FLASH_DRIVE));
        assertTrue(output.contains("OpenWASM BIOS"), output);
        assertTrue(output.contains("v0.2"), output);
        assertTrue(output.contains("Ready."), output);

        String count = runRom("count.wat", List.of(), filesystemWith(ComponentType.SSD));
        assertTrue(count.startsWith("Count: 1 2 3 4 5 6 7 8 9 10"), count);
    }

    @Test
    void stopsExecutingWhenThreadIsInterrupted() throws Exception {
        AtomicReference<ComputerRuntime.RunResult> result = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            try {
                result.set(ComputerRuntime.execute("spin",
                        "(module (func (export \"run\") (loop $l (br $l))))".getBytes(StandardCharsets.UTF_8),
                        List.of(), filesystemWith(ComponentType.SSD), s -> {
                        }));
            } finally {
                done.countDown();
            }
        }, "runtime-interrupt-test");
        worker.setDaemon(true);
        worker.start();
        Thread.sleep(300L);
        assertTrue(done.getCount() > 0, "infinite loop finished unexpectedly");
        worker.interrupt();
        assertTrue(done.await(5, TimeUnit.SECONDS), "runtime did not react to thread interrupt");
        ComputerRuntime.RunResult runResult = result.get();
        assertNotNull(runResult);
        assertTrue(runResult.interrupted(), "expected interrupted result, got " + runResult);
    }

    @Test
    void fileSystemHostImportsWork() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        String wat = """
                (module
                  (import "env" "fs_write" (func $fs_write (param i32 i32 i32 i32) (result i32)))
                  (import "env" "fs_read" (func $fs_read (param i32 i32 i32 i32) (result i32)))
                  (import "env" "fs_count" (func $fs_count (result i32)))
                  (import "env" "fs_list" (func $fs_list (param i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "data.txt")
                  (data (i32.const 32) "hello disk")
                  (data (i32.const 128) "boot.wat")
                  (func (export "run")
                    (local $n i32)
                    (drop (call $fs_write (i32.const 0) (i32.const 8) (i32.const 32) (i32.const 10)))
                    (local.set $n (call $fs_read (i32.const 0) (i32.const 8) (i32.const 256) (i32.const 64)))
                    (call $print (i32.const 256) (local.get $n)))
                  (func (export "count")
                    (call $print (i32.const 32) (call $fs_count))))
                """;
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute("io.wat",
                wat.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append);
        assertTrue(result.ok(), result.error());
        assertEquals("hello disk", out.toString());
        // Relative file names resolve against cwd (/mnt/ssd), not a flat global disk.
        assertEquals("hello disk", readText(filesystem.drives().get(0).filesystem(), "/data.txt"));
        assertEquals("hello disk", new String(filesystem.readFile("data.txt"), StandardCharsets.UTF_8));

        // Reading a bare name that is not on the drive falls back to the built-in ROM.
        String readBoot = """
                (module
                  (import "env" "fs_read" (func $fs_read (param i32 i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "boot.wat")
                  (func (export "run")
                    (local $n i32)
                    (local.set $n (call $fs_read (i32.const 0) (i32.const 8) (i32.const 256) (i32.const 64)))
                    (call $print (i32.const 256) (local.get $n))))
                """;
        StringBuilder bootOut = new StringBuilder();
        ComputerRuntime.RunResult boot = ComputerRuntime.execute("read.wat",
                readBoot.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, bootOut::append);
        assertTrue(boot.ok(), boot.error());
        assertTrue(bootOut.toString().startsWith("(module"), bootOut.toString());
        assertTrue(filesystem.listAllFiles().contains("/bin/boot.wat"));
        assertTrue(filesystem.listAllFiles().contains("/mnt/ssd/data.txt"));
    }

    @Test
    void reportsCompileAndRuntimeErrors() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        ComputerRuntime.RunResult compile = ComputerRuntime.execute("bad", "(module".getBytes(StandardCharsets.UTF_8), List.of(), filesystem, s -> {
        });
        assertFalse(compile.ok());
        assertNotNull(compile.error());

        ComputerRuntime.RunResult trap = ComputerRuntime.execute("trap", "(module (func (export \"run\") unreachable))".getBytes(StandardCharsets.UTF_8), List.of(), filesystem, s -> {
        });
        assertFalse(trap.ok());
        assertNotNull(trap.error());

        ComputerRuntime.RunResult noExport = ComputerRuntime.execute("empty", "(module (memory (export \"memory\") 1))".getBytes(StandardCharsets.UTF_8), List.of(), filesystem, s -> {
        });
        assertFalse(noExport.ok());
    }

    @Test
    void shellHandlesLinuxLikeCommandsAndPaths() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD, ComponentType.HDD,
                ComponentType.FLASH_DRIVE, ComponentType.BIOS_FLASH_DRIVE);
        TerminalBuffer terminal = new TerminalBuffer();

        Shell.Outcome run = Shell.execute("run echo hello world", FULL_HARDWARE, filesystem, terminal);
        assertEquals(Shell.Kind.RUN, run.kind());
        assertEquals("echo.wat", run.name());
        assertEquals(List.of("echo.wat", "hello", "world"), run.args());

        Shell.execute("pwd", FULL_HARDWARE, filesystem, terminal);
        assertEquals(Shell.Kind.HANDLED, Shell.execute("write notes.txt hello there", FULL_HARDWARE, filesystem, terminal).kind());
        assertEquals("hello there\n", new String(filesystem.readFile("notes.txt"), StandardCharsets.UTF_8));
        Shell.execute("ls", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("cat notes.txt", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("sysinfo", FULL_HARDWARE, filesystem, terminal);

        List<String> lines = snapshot(terminal);
        assertTrue(lines.stream().anyMatch(l -> l.equals("/mnt/ssd")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("notes.txt")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.equals("hello there")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("CPU: 1")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("BIOS flash: 1")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("Storage:")), lines.toString());

        // Linux-like system tree.
        Shell.execute("ls /", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("cat /etc/hostname", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("ls /bin", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("ls /mnt", FULL_HARDWARE, filesystem, terminal);
        lines = snapshot(terminal);
        assertTrue(lines.stream().anyMatch(l -> l.contains("bin/") && l.contains("mnt/")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.equals("wasm-os")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("boot.wat")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("ssd/") && l.contains("hdd/")
                && l.contains("flash/") && l.contains("bios/")), lines.toString());

        // Navigate, create nested directories, copy/move/delete across drives.
        assertEquals(Shell.Kind.HANDLED, Shell.execute("cd /mnt/hdd", FULL_HARDWARE, filesystem, terminal).kind());
        assertEquals("/mnt/hdd", filesystem.cwd());
        Shell.execute("echo hello > file.txt", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("echo world >> file.txt", FULL_HARDWARE, filesystem, terminal);
        assertEquals("hello\nworld\n", new String(filesystem.readFile("/mnt/hdd/file.txt"), StandardCharsets.UTF_8));
        Shell.execute("mkdir -p docs/notes", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("touch docs/notes/todo.txt", FULL_HARDWARE, filesystem, terminal);
        assertTrue(filesystem.isFile("/mnt/hdd/docs/notes/todo.txt"));
        Shell.execute("cp -r docs /mnt/ssd/docs-copy", FULL_HARDWARE, filesystem, terminal);
        assertTrue(filesystem.isFile("/mnt/ssd/docs-copy/notes/todo.txt"));
        Shell.execute("mv /mnt/ssd/docs-copy/notes/todo.txt /mnt/ssd/todo-moved.txt", FULL_HARDWARE, filesystem, terminal);
        assertFalse(filesystem.exists("/mnt/ssd/docs-copy/notes/todo.txt"));
        assertTrue(filesystem.isFile("/mnt/ssd/todo-moved.txt"));
        Shell.execute("rm /mnt/ssd/todo-moved.txt", FULL_HARDWARE, filesystem, terminal);
        assertFalse(filesystem.exists("/mnt/ssd/todo-moved.txt"));
        Shell.execute("rmdir docs", FULL_HARDWARE, filesystem, terminal);
        assertTrue(filesystem.exists("/mnt/hdd/docs"));
        Shell.execute("rm -r docs", FULL_HARDWARE, filesystem, terminal);
        assertFalse(filesystem.exists("/mnt/hdd/docs"));

        // cd shortcuts and tilde.
        Shell.execute("cd /mnt/ssd", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("cd -", FULL_HARDWARE, filesystem, terminal);
        assertEquals("/mnt/hdd", filesystem.cwd());
        Shell.execute("cd ~", FULL_HARDWARE, filesystem, terminal);
        assertEquals("/mnt/ssd", filesystem.cwd());
        Shell.execute("cd ..", FULL_HARDWARE, filesystem, terminal);
        assertEquals("/mnt", filesystem.cwd());
        Shell.execute("ls", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("cd /tmp", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("write temp.txt hi", FULL_HARDWARE, filesystem, terminal);
        assertEquals("hi\n", new String(filesystem.readFile("/tmp/temp.txt"), StandardCharsets.UTF_8));
        Shell.execute("rm temp.txt", FULL_HARDWARE, filesystem, terminal);
        assertFalse(filesystem.exists("/tmp/temp.txt"));

        // Read-only system paths and protected mounts.
        Shell.execute("write /etc/foo nope", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("mkdir /etc/newdir", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("rm -r /mnt/ssd", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("rm -r /", FULL_HARDWARE, filesystem, terminal);
        lines = snapshot(terminal);
        assertTrue(lines.stream().anyMatch(l -> l.contains("Read-only file system")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("Device or resource busy")), lines.toString());
        assertTrue(filesystem.exists("/mnt/ssd/notes.txt"));

        // mount / df
        Shell.execute("mount", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("df", FULL_HARDWARE, filesystem, terminal);
        lines = snapshot(terminal);
        assertTrue(lines.stream().anyMatch(l -> l.contains("ssd on /mnt/ssd type ssd")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("tmpfs on /tmp type tmpfs")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("Total storage:")), lines.toString());

        // micro opens the built-in editor for writable targets only.
        Shell.execute("cd /mnt/ssd", FULL_HARDWARE, filesystem, terminal);
        Shell.Outcome edit = Shell.execute("micro notes.txt", FULL_HARDWARE, filesystem, terminal);
        assertEquals(Shell.Kind.OPEN_EDITOR, edit.kind());
        assertEquals("/mnt/ssd/notes.txt", edit.editPath());
        Shell.Outcome newEdit = Shell.execute("micro /mnt/hdd/program", FULL_HARDWARE, filesystem, terminal);
        assertEquals(Shell.Kind.OPEN_EDITOR, newEdit.kind());
        assertEquals("/mnt/hdd/program.wat", newEdit.editPath());
        assertEquals(Shell.Kind.HANDLED, Shell.execute("micro /etc/hostname", FULL_HARDWARE, filesystem, terminal).kind());
        assertTrue(snapshot(terminal).stream().anyMatch(l -> l.contains("micro: /etc/hostname: Read-only file system")));
        assertEquals(Shell.Kind.HANDLED, Shell.execute("micro /mnt/ssd/no-such-dir/file.txt", FULL_HARDWARE, filesystem, terminal).kind());

        // Running a program from a drive and from /bin.
        filesystem.writeFile("/mnt/ssd/my.wat",
                "(module (func (export \"run\")))".getBytes(StandardCharsets.UTF_8));
        Shell.Outcome driveRun = Shell.execute("run my", FULL_HARDWARE, filesystem, terminal);
        assertEquals(Shell.Kind.RUN, driveRun.kind());
        assertEquals("my.wat", driveRun.name());
        Shell.Outcome binRun = Shell.execute("run /bin/hello.wat", FULL_HARDWARE, filesystem, terminal);
        assertEquals(Shell.Kind.RUN, binRun.kind());
        assertEquals("/bin/hello.wat", binRun.name());
        Shell.execute("run missing-program", FULL_HARDWARE, filesystem, terminal);
        assertTrue(snapshot(terminal).stream().anyMatch(l -> l.contains("program not found")));

        assertEquals(Shell.Kind.POWER_OFF, Shell.execute("shutdown", FULL_HARDWARE, filesystem, terminal).kind());
        assertEquals(Shell.Kind.REBOOT, Shell.execute("reboot", FULL_HARDWARE, filesystem, terminal).kind());
    }

    private static List<String> snapshot(TerminalBuffer terminal) {
        return new ArrayList<>(terminal.lines());
    }

    @Test
    void shellReportsErrorsAndSupportsQuoting() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        TerminalBuffer terminal = new TerminalBuffer();
        Shell.execute("echo \"hello   world\" > quoted.txt", FULL_HARDWARE, filesystem, terminal);
        assertEquals("hello   world\n", new String(filesystem.readFile("quoted.txt"), StandardCharsets.UTF_8));
        Shell.execute("echo 'single quoted' > single.txt", FULL_HARDWARE, filesystem, terminal);
        assertEquals("single quoted\n", new String(filesystem.readFile("single.txt"), StandardCharsets.UTF_8));
        Shell.execute("cat missing.txt", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("cd missing-dir", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("rm -r", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("not-a-command", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("echo \"unterminated", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("mkdir a", FULL_HARDWARE, filesystem, terminal);
        Shell.execute("mkdir a", FULL_HARDWARE, filesystem, terminal);
        List<String> lines = snapshot(terminal);
        assertTrue(lines.stream().anyMatch(l -> l.contains("cat: missing.txt: No such file or directory")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("cd: missing-dir: No such file or directory")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("rm: missing operand")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("Unknown command: not-a-command")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("unterminated quote")), lines.toString());
        assertTrue(lines.stream().anyMatch(l -> l.contains("mkdir: a: File exists")), lines.toString());
    }

    @Test
    void hardwareRequiresBiosFlashAndSumsStorage() {
        HardwareInfo empty = HardwareInfo.EMPTY;
        assertFalse(empty.canBoot());
        assertTrue(empty.missingForBoot().contains("BIOS flash drive"), empty.missingForBoot().toString());
        assertEquals(0, empty.storageBytes());

        HardwareInfo noBios = new HardwareInfo(1, 1, 1, 1, 1, 1, 0);
        assertFalse(noBios.canBoot());
        assertTrue(noBios.missingForBoot().contains("BIOS flash drive"));

        HardwareInfo complete = new HardwareInfo(1, 1, 1, 1, 1, 1, 1);
        assertTrue(complete.canBoot());
        assertTrue(complete.missingForBoot().isEmpty());
        assertEquals(VirtualFileSystem.FLASH_CAPACITY + VirtualFileSystem.BIOS_FLASH_CAPACITY
                        + VirtualFileSystem.SSD_CAPACITY + VirtualFileSystem.HDD_CAPACITY,
                complete.storageBytes());
        assertEquals(44 * 1024 * 1024, complete.storageBytes());
    }

    @Test
    void virtualFileSystemStoresArbitraryHierarchicalDataAndSerializes() {
        VirtualFileSystem fs = new VirtualFileSystem(VirtualFileSystem.SSD_CAPACITY);
        assertNull(fs.mkdir("/a/b", true));
        assertNull(fs.mkdir("/a/b", true));
        assertNotNull(fs.mkdir("/a/b", false));

        byte[] arbitrary = new byte[1000];
        for (int i = 0; i < arbitrary.length; i++) {
            arbitrary[i] = (byte) (i * 31 + 7);
        }
        assertNull(fs.writeFile("/a/b/data.bin", arbitrary));
        assertArrayEquals(arbitrary, fs.readFile("/a/b/data.bin"));
        assertEquals(1000, fs.size("/a/b/data.bin"));
        assertTrue(fs.isDirty());
        assertTrue(fs.isDirectory("/a/b"));
        assertNull(fs.writeFile("/a/b/new.bin", new byte[]{1, 2, 3}));

        // Invalid names, missing parents and depth limits.
        assertNotNull(fs.writeFile("/a/b/bad name.txt", new byte[]{1}));
        assertNotNull(fs.writeFile("/a/missing/file.txt", new byte[]{1}));
        assertNotNull(fs.writeFile("/" + "x".repeat(VirtualFileSystem.MAX_NAME_LENGTH + 1), new byte[]{1}));
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < VirtualFileSystem.MAX_DEPTH + 1; i++) {
            deep.append("/d").append(i);
        }
        assertNotNull(fs.mkdir(deep.toString(), true));
        assertNotNull(fs.writeFile("/big.bin", new byte[VirtualFileSystem.MAX_FILE_SIZE + 1]));

        // Directories must be deleted recursively when non-empty.
        assertNotNull(fs.delete("/a", false));
        assertEquals("Directory not empty", fs.delete("/a", false));
        assertNull(fs.delete("/a", true));
        assertFalse(fs.exists("/a"));

        // Capacity accounting and overwrite semantics.
        VirtualFileSystem small = new VirtualFileSystem(10);
        assertNull(small.writeFile("/one.bin", new byte[6]));
        assertNotNull(small.writeFile("/two.bin", new byte[5]));
        assertEquals("Disk full (11 > 10 bytes)", small.writeFile("/two.bin", new byte[5]));
        assertNull(small.writeFile("/one.bin", new byte[10]));
        assertEquals(10, small.usedBytes());
        assertNotNull(small.writeFile("/one.bin", new byte[11]));

        // Binary serialization / deserialization keeps tree and arbitrary bytes.
        VirtualFileSystem image = new VirtualFileSystem(VirtualFileSystem.SSD_CAPACITY);
        image.mkdir("/nested/deeper", true);
        image.writeFile("/nested/deeper/blob.bin", arbitrary);
        byte[] blob = DriveStorage.serializeForItem(image);
        assertFalse(image.isDirty());
        VirtualFileSystem restored = VirtualFileSystem.deserialize(blob, VirtualFileSystem.SSD_CAPACITY);
        assertTrue(restored.isDirectory("/nested/deeper"));
        assertArrayEquals(arbitrary, restored.readFile("/nested/deeper/blob.bin"));
        assertEquals(List.of(new VirtualFileSystem.Entry("nested", true, 0)), restored.list("/"));

        assertThrows(IllegalArgumentException.class,
                () -> VirtualFileSystem.deserialize(new byte[]{1, 2, 3, 4}, VirtualFileSystem.SSD_CAPACITY));
        assertThrows(IllegalArgumentException.class,
                () -> VirtualFileSystem.deserialize(blob, 100));

        // Per-directory and total node caps keep serialization bounded.
        VirtualFileSystem wide = new VirtualFileSystem(VirtualFileSystem.HDD_CAPACITY);
        for (int i = 0; i < VirtualFileSystem.MAX_CHILDREN; i++) {
            assertNull(wide.writeFile("/f" + i, new byte[0]), "entry " + i);
        }
        assertNotNull(wide.writeFile("/overflow", new byte[0]));
    }

    @Test
    void computerFilesystemMountsDrivesAndSeparatesStorage() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD, ComponentType.SSD,
                ComponentType.FLASH_DRIVE, ComponentType.BIOS_FLASH_DRIVE);
        assertEquals(List.of("ssd", "ssd2", "flash", "bios"),
                filesystem.mounts().stream().filter(m -> !m.name().equals("tmpfs"))
                        .map(ComputerFilesystem.MountStatus::name).toList());
        assertEquals("/mnt/ssd", filesystem.cwd());
        assertEquals("/mnt/ssd", filesystem.homePath());
        assertEquals(VirtualFileSystem.SSD_CAPACITY * 2 + VirtualFileSystem.FLASH_CAPACITY
                + VirtualFileSystem.BIOS_FLASH_CAPACITY, filesystem.capacityBytes());

        // Each drive has independent storage.
        assertNull(filesystem.writeFile("a.txt", new byte[]{1, 2, 3}));
        assertNull(filesystem.writeFile("/mnt/ssd2/a.txt", new byte[]{9}));
        assertArrayEquals(new byte[]{1, 2, 3},
                filesystem.drives().get(0).filesystem().readFile("/a.txt"));
        assertArrayEquals(new byte[]{9},
                filesystem.drives().get(1).filesystem().readFile("/a.txt"));
        assertEquals(4, filesystem.usedBytes());

        // Copy and move across physical drives.
        assertNull(filesystem.copy("a.txt", "/mnt/flash/copied.txt", false));
        assertArrayEquals(new byte[]{1, 2, 3},
                filesystem.drives().get(2).filesystem().readFile("/copied.txt"));
        assertNull(filesystem.move("/mnt/flash/copied.txt", "/mnt/bios/moved.txt"));
        assertFalse(filesystem.exists("/mnt/flash/copied.txt"));
        assertTrue(filesystem.isFile("/mnt/bios/moved.txt"));

        // Copying the read-only /bin tree onto a drive works.
        assertNotNull(filesystem.copy("/bin", "/mnt/ssd/bin", false));
        assertNull(filesystem.copy("/bin", "/mnt/ssd/bin", true));
        assertTrue(filesystem.isFile("/mnt/ssd/bin/boot.wat"));
        assertNotNull(filesystem.delete("/mnt/ssd/bin", false));
        assertNull(filesystem.delete("/mnt/ssd/bin", true));

        // System paths are read-only and mount roots cannot be removed.
        assertEquals("Read-only file system", filesystem.writeFile("/etc/test", new byte[]{1}));
        assertEquals("Read-only file system", filesystem.mkdir("/usr/local", true));
        assertEquals("Read-only file system", filesystem.delete("/bin/hello.wat", true));
        assertEquals("Device or resource busy", filesystem.delete("/mnt/ssd", true));
        assertEquals("Device or resource busy", filesystem.delete("/tmp", true));
        assertFalse(filesystem.isWritable("/etc/hostname"));
        assertTrue(filesystem.isWritable("/tmp/test"));
        assertTrue(filesystem.isWritable("/mnt/ssd/test"));

        // ROM fallback only when the relative file is not on disk.
        assertNotNull(filesystem.readFileOrRom("boot.wat"));
        filesystem.writeFile("boot.wat", "custom".getBytes(StandardCharsets.UTF_8));
        assertEquals("custom", new String(filesystem.readFileOrRom("boot.wat"), StandardCharsets.UTF_8));
        assertEquals("custom", new String(filesystem.readFile("boot.wat"), StandardCharsets.UTF_8));
        assertNotNull(filesystem.readFileOrRom("/bin/hello.wat"));
        assertNotNull(filesystem.listAllFiles());
        assertTrue(filesystem.listAllFiles().contains("/etc/hostname") || filesystem.listAllFiles().stream()
                .anyMatch(p -> p.startsWith("/mnt/ssd/")));

        // tmpfs is writable in RAM and cleared independently.
        assertEquals("/tmp", normalizeCwdAfterChangingTo(filesystem, "/tmp"));
        assertNull(filesystem.writeFile("scratch.bin", new byte[]{4, 5}));
        assertArrayEquals(new byte[]{4, 5}, filesystem.readFile("/tmp/scratch.bin"));
        filesystem.clearTmpfs();
        assertFalse(filesystem.exists("/tmp/scratch.bin"));

        // Removing the current drive resets cwd to the new home mount.
        MountedDrive ssd1 = filesystem.drives().get(0);
        MountedDrive ssd2 = filesystem.drives().get(1);
        MountedDrive flash = filesystem.drives().get(2);
        MountedDrive bios = filesystem.drives().get(3);
        filesystem.setCwd("/mnt/ssd");
        filesystem.setDrives(List.of(ssd2, flash, bios));
        assertEquals("/mnt/ssd", filesystem.cwd());
        assertEquals("/mnt/ssd", ssd2.mountPath());
        assertEquals(List.of("ssd", "flash", "bios"),
                filesystem.mounts().stream().filter(m -> !m.name().equals("tmpfs"))
                        .map(ComputerFilesystem.MountStatus::name).toList());
        // ssd1's data is still on its own filesystem object.
        assertTrue(ssd1.filesystem().isFile("/a.txt"));
        filesystem.setDrives(List.of(ssd1, ssd2, flash, bios));
        assertTrue(filesystem.exists("/mnt/ssd/a.txt"));
        assertTrue(filesystem.exists("/mnt/ssd2/a.txt"));

        // No drives means no writable storage, but the system tree still exists.
        ComputerFilesystem empty = new ComputerFilesystem();
        assertFalse(empty.hasStorage());
        assertEquals(0, empty.capacityBytes());
        assertTrue(empty.isDirectory("/bin"));
        assertEquals("Read-only file system", empty.writeFile("/hello.txt", new byte[]{1}));
        assertEquals("No such file or directory", empty.writeFile("/mnt/ssd/hello.txt", new byte[]{1}));
    }

    private static String normalizeCwdAfterChangingTo(ComputerFilesystem filesystem, String path) {
        assertNull(filesystem.changeCwd(path));
        return filesystem.cwd();
    }

    @Test
    void driveStorageInitializesBiosAndPersistsPerDriveData() {
        VirtualFileSystem flash = DriveStorage.loadFromBlob(null, ComponentType.FLASH_DRIVE);
        assertEquals(VirtualFileSystem.FLASH_CAPACITY, flash.capacityBytes());
        assertTrue(flash.list("/").isEmpty());
        assertEquals(0, flash.usedBytes());

        VirtualFileSystem ssd = DriveStorage.loadFromBlob(null, ComponentType.SSD);
        assertEquals(0, ssd.usedBytes());
        VirtualFileSystem hdd = DriveStorage.loadFromBlob(null, ComponentType.HDD);
        assertEquals(0, hdd.usedBytes());

        VirtualFileSystem bios = DriveStorage.loadFromBlob(null, ComponentType.BIOS_FLASH_DRIVE);
        assertEquals(VirtualFileSystem.BIOS_FLASH_CAPACITY, bios.capacityBytes());
        assertTrue(bios.isFile("/core.wasm"));
        assertTrue(EditorLimits.hasWasmMagic(bios.readFile("/core.wasm")));
        assertEquals(Rom.core().length, bios.size("/core.wasm"));
        assertTrue(readText(bios, "/version.txt").contains("OpenWASM BIOS v0.3"));
        assertTrue(readText(bios, "/README.txt").contains("core.wasm"));
        assertTrue(bios.usedBytes() > 0 && bios.usedBytes() < bios.capacityBytes());

        // Data written to one drive round-trips through item NBT bytes and does not leak to another.
        byte[] binary = new byte[512];
        for (int i = 0; i < binary.length; i++) {
            binary[i] = (byte) (255 - i);
        }
        flash.mkdir("/projects/demo", true);
        flash.writeFile("/projects/demo/payload.bin", binary);
        flash.writeFile("/readme.txt", "USB data".getBytes(StandardCharsets.UTF_8));
        byte[] flashBlob = DriveStorage.serializeForItem(flash);
        VirtualFileSystem reloadedFlash = DriveStorage.loadFromBlob(flashBlob, ComponentType.FLASH_DRIVE);
        assertArrayEquals(binary, reloadedFlash.readFile("/projects/demo/payload.bin"));
        assertEquals("USB data", readText(reloadedFlash, "/readme.txt"));
        assertFalse(reloadedFlash.isDirty());

        VirtualFileSystem untouchedSsd = DriveStorage.loadFromBlob(null, ComponentType.SSD);
        assertTrue(untouchedSsd.list("/").isEmpty());

        // Corrupt images fall back to a clean drive (BIOS gets its firmware files again).
        VirtualFileSystem repairedFlash = DriveStorage.loadFromBlob(new byte[]{1, 2, 3, 4}, ComponentType.FLASH_DRIVE);
        assertTrue(repairedFlash.list("/").isEmpty());
        VirtualFileSystem repairedBios = DriveStorage.loadFromBlob(new byte[]{1, 2, 3, 4}, ComponentType.BIOS_FLASH_DRIVE);
        assertTrue(repairedBios.isFile("/core.wasm"));
    }

    @Test
    void editorFileNamesWork() {
        assertEquals("main.wat", VirtualFileSystem.editorFileName("main"));
        assertEquals("notes.txt", VirtualFileSystem.editorFileName(" notes.txt "));
        assertEquals("main.wat", VirtualFileSystem.editorFileName("  "));
        assertEquals("/mnt/ssd/foo.wat", VirtualFileSystem.editorFileName("/mnt/ssd/foo"));
        assertEquals("dir/file.txt", VirtualFileSystem.editorFileName("dir/file.txt"));
        assertEquals("/mnt/ssd", VirtualFileSystem.dirname("/mnt/ssd/file.txt"));
        assertEquals("/", VirtualFileSystem.dirname("/file.txt"));
        assertEquals("file.txt", VirtualFileSystem.basename("/mnt/ssd/file.txt"));
    }

    @Test
    void terminalBufferWrapsLimitsAndCapturesOutput() {
        TerminalBuffer buffer = new TerminalBuffer();
        buffer.write("one\r\ntwo");
        buffer.ensureNewline();
        assertEquals(List.of("one", "two"), buffer.lines());
        buffer.write("three");
        buffer.println("");
        assertEquals(List.of("one", "two", "three"), buffer.lines().subList(0, 3));
        for (int i = 0; i < 500; i++) {
            buffer.println("line " + i);
        }
        assertTrue(buffer.lines().size() <= TerminalBuffer.MAX_LINES + 1);

        buffer.beginCapture();
        buffer.println("captured line");
        buffer.write("partial\n");
        String captured = buffer.endCapture();
        assertEquals("captured line\npartial\n", captured);
        assertFalse(buffer.lines().stream().anyMatch(l -> l.contains("captured line")));
    }
}
