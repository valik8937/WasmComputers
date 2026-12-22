package com.example.wasmtest.computer;

import com.example.wasmtest.component.ComponentType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** End-to-end tests of the additive Host ABI host imports running real WAT modules. */
class HostAbiTest {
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

    private static String runWat(String name, String wat, ComputerFilesystem filesystem) {
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute(name,
                wat.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append);
        assertTrue(result.ok(), "program failed: " + result.error());
        return out.toString();
    }

    private static String runWatWithSession(String name, String wat, ComputerFilesystem filesystem,
                                            ExecutionSession session) {
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute(name,
                wat.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append,
                ComputerRuntime.ExecutionLimits.defaults(), new RunGuard(), List.of(), session);
        assertTrue(result.ok(), "program failed: " + result.error());
        return out.toString();
    }

    @Test
    void abiVersionAndMonotonicClock() {
        String wat = """
                (module
                  (import "env" "abi_version" (func $abi (result i32)))
                  (import "env" "clock_mono_ms" (func $clock (result i64)))
                  (import "env" "sleep_ms" (func $sleep (param i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "OK\\n")
                  (data (i32.const 16) "FAIL\\n")
                  (func (export "run")
                    (local $t1 i64)
                    (local $t2 i64)
                    (local.set $t1 (call $clock))
                    (drop (call $sleep (i32.const 20)))
                    (local.set $t2 (call $clock))
                    (if (i32.eq (call $abi) (i32.const 2))
                      (then
                        (if (i64.ge_u (local.get $t2) (local.get $t1))
                          (then (call $print (i32.const 0) (i32.const 3)))
                          (else (call $print (i32.const 16) (i32.const 5)))))
                      (else (call $print (i32.const 16) (i32.const 5))))))
                """;
        assertEquals("OK\n", runWat("abi.wat", wat, filesystemWith(ComponentType.SSD)));
    }

    @Test
    void sysPowerQueuesRequestAndValidatesCommand() {
        AtomicInteger command = new AtomicInteger(-1);
        try (ExecutionSession session = new ExecutionSession(5000, command::set)) {
            String wat = """
                    (module
                      (import "env" "sys_power" (func $power (param i32) (result i32)))
                      (import "env" "print" (func $print (param i32 i32)))
                      (memory (export "memory") 1)
                      (data (i32.const 0) "OK\\n")
                      (data (i32.const 16) "FAIL\\n")
                      (func (export "run")
                        (if (i32.eq (call $power (i32.const 1)) (i32.const 0))
                          (then
                            (if (i32.eq (call $power (i32.const 9)) (i32.const -106))
                              (then (call $print (i32.const 0) (i32.const 3)))
                              (else (call $print (i32.const 16) (i32.const 5)))))
                          (else (call $print (i32.const 16) (i32.const 5))))))
                    """;
            assertEquals("OK\n", runWatWithSession("power.wat", wat, filesystemWith(ComponentType.SSD), session));
            assertEquals(HostAbi.POWER_REBOOT, command.get());
        }
    }

    @Test
    void evPullDeliversRawEventsAndHandlesTimeoutAndSmallBuffer() {
        try (ExecutionSession session = new ExecutionSession(5000, null)) {
            session.events().pushChar('A');
            session.events().pushChar('B');
            String wat = """
                    (module
                      (import "env" "ev_pull" (func $pull (param i32 i32 i32) (result i32)))
                      (import "env" "print" (func $print (param i32 i32)))
                      (memory (export "memory") 1)
                  (data (i32.const 0) "123456")
                      (func (export "run")
                        (local $n i32)
                        ;; A: 8-byte header + 4-byte codepoint
                        (local.set $n (call $pull (i32.const 0) (i32.const 256) (i32.const 64)))
                        (if (i32.eq (local.get $n) (i32.const 12))
                          (then
                            (if (i32.eq (i32.load (i32.const 256)) (i32.const 2))
                              (then
                                (if (i32.eq (i32.load (i32.const 260)) (i32.const 4))
                                  (then
                                    (if (i32.eq (i32.load (i32.const 264)) (i32.const 65))
                                      (then (call $print (i32.const 0) (i32.const 1))))))))))
                        ;; B must stay queued when the buffer is too small
                        (local.set $n (call $pull (i32.const 0) (i32.const 256) (i32.const 8)))
                        (if (i32.eq (local.get $n) (i32.const -117))
                          (then (call $print (i32.const 1) (i32.const 1))))
                        ;; B is delivered on retry
                        (local.set $n (call $pull (i32.const 0) (i32.const 256) (i32.const 64)))
                        (if (i32.eq (local.get $n) (i32.const 12))
                          (then
                            (if (i32.eq (i32.load (i32.const 264)) (i32.const 66))
                              (then (call $print (i32.const 2) (i32.const 1))))))
                        ;; queue is empty now: a 1 ms wait times out with 0
                        (local.set $n (call $pull (i32.const 1) (i32.const 256) (i32.const 64)))
                        (if (i32.eq (local.get $n) (i32.const 0))
                          (then (call $print (i32.const 3) (i32.const 1))))
                        ;; too-small cap is rejected before the invalid pointer is checked
                        (if (i32.eq (call $pull (i32.const 0) (i32.const 2147483647) (i32.const 4)) (i32.const -106))
                          (then (call $print (i32.const 4) (i32.const 1))))
                        ;; valid cap + invalid pointer -> EFAULT
                        (if (i32.eq (call $pull (i32.const 0) (i32.const 2147483647) (i32.const 64)) (i32.const -111))
                          (then (call $print (i32.const 5) (i32.const 1))))))
                    """;
            assertEquals("123456", runWatWithSession("events.wat", wat, filesystemWith(ComponentType.SSD), session));
        }
    }

    @Test
    void fsStatReturnsBinaryStructAndTypedErrors() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        filesystem.writeFile("file.txt", "hello".getBytes(StandardCharsets.UTF_8));
        filesystem.mkdir("dir", false);
        String wat = """
                (module
                  (import "env" "fs_stat_ex" (func $stat (param i32 i32 i32 i32) (result i32)))
                  (import "env" "fs_mkdir_ex" (func $mkdir (param i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "file.txt")
                  (data (i32.const 32) "dir")
                  (data (i32.const 64) "/etc/hostname")
                  (data (i32.const 96) "missing")
                  (data (i32.const 128) "/etc/new")
                  (data (i32.const 160) "1234567890")
                  (func (export "run")
                    ;; file: size=5, flags=writable
                    (if (i32.eq (call $stat (i32.const 0) (i32.const 8) (i32.const 512) (i32.const 16)) (i32.const 0))
                      (then
                        (if (i64.eq (i64.load (i32.const 512)) (i64.const 5))
                          (then
                            (if (i32.eq (i32.load (i32.const 520)) (i32.const 2))
                              (then (call $print (i32.const 160) (i32.const 1))))))))
                    ;; dir: flags=is_dir|writable
                    (if (i32.eq (call $stat (i32.const 32) (i32.const 3) (i32.const 512) (i32.const 16)) (i32.const 0))
                      (then
                        (if (i32.eq (i32.load (i32.const 520)) (i32.const 3))
                          (then (call $print (i32.const 161) (i32.const 1))))))
                    ;; system file: flags=0
                    (if (i32.eq (call $stat (i32.const 64) (i32.const 13) (i32.const 512) (i32.const 16)) (i32.const 0))
                      (then
                        (if (i32.eq (i32.load (i32.const 520)) (i32.const 0))
                          (then (call $print (i32.const 162) (i32.const 1))))))
                    ;; missing -> ENOENT
                    (if (i32.eq (call $stat (i32.const 96) (i32.const 7) (i32.const 512) (i32.const 16)) (i32.const -100))
                      (then (call $print (i32.const 163) (i32.const 1))))
                    ;; too small output buffer -> ERANGE
                    (if (i32.eq (call $stat (i32.const 0) (i32.const 8) (i32.const 512) (i32.const 8)) (i32.const -117))
                      (then (call $print (i32.const 164) (i32.const 1))))
                    ;; invalid guest pointer -> EFAULT
                    (if (i32.eq (call $stat (i32.const 2147483647) (i32.const 1) (i32.const 512) (i32.const 16)) (i32.const -111))
                      (then (call $print (i32.const 165) (i32.const 1))))
                    ;; mkdir existing -> EEXIST
                    (if (i32.eq (call $mkdir (i32.const 32) (i32.const 3)) (i32.const -101))
                      (then (call $print (i32.const 166) (i32.const 1))))
                    ;; mkdir on read-only tree -> EROFS
                    (if (i32.eq (call $mkdir (i32.const 128) (i32.const 8)) (i32.const -103))
                      (then (call $print (i32.const 167) (i32.const 1))))
                    ;; missing path + small buffer: buffer validation (ERANGE) comes first
                    (if (i32.eq (call $stat (i32.const 96) (i32.const 7) (i32.const 512) (i32.const 8)) (i32.const -117))
                      (then (call $print (i32.const 168) (i32.const 1))))
                    ;; invalid path pointer + small buffer: guest memory (EFAULT) comes first
                    (if (i32.eq (call $stat (i32.const 2147483647) (i32.const 1) (i32.const 512) (i32.const 8)) (i32.const -111))
                      (then (call $print (i32.const 169) (i32.const 1))))))
                """;
        assertEquals("1234567890", runWat("stat.wat", wat, filesystem));
    }

    @Test
    void pathLengthLimitIsEnforced() {
        String longPath = "a".repeat(HostAbi.MAX_PATH_BYTES + 1);
        String wat = """
                (module
                  (import "env" "fs_stat_ex" (func $stat (param i32 i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "%s")
                  (data (i32.const 512) "OK\\n")
                  (data (i32.const 528) "FAIL\\n")
                  (func (export "run")
                    (if (i32.eq (call $stat (i32.const 0) (i32.const %d) (i32.const 1024) (i32.const 16)) (i32.const -108))
                      (then (call $print (i32.const 512) (i32.const 3)))
                      (else (call $print (i32.const 528) (i32.const 5))))))
                """.formatted(longPath, longPath.length());
        assertEquals("OK\n", runWat("long.wat", wat, filesystemWith(ComponentType.SSD)));
    }

    @Test
    void fdAndRangeIoExWorkEndToEnd() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        filesystem.writeFile("file.txt", "hello".getBytes(StandardCharsets.UTF_8));
        filesystem.mkdir("dir", false);
        String wat = """
                (module
                  (import "env" "fs_open_ex" (func $open (param i32 i32 i32) (result i32)))
                  (import "env" "fd_read_ex" (func $read (param i32 i32 i32) (result i32)))
                  (import "env" "fd_write_ex" (func $write (param i32 i32 i32) (result i32)))
                  (import "env" "fs_seek_ex" (func $seek (param i32 i32 i32) (result i32)))
                  (import "env" "fd_close_ex" (func $close (param i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "file.txt")
                  (data (i32.const 16) "missing")
                  (data (i32.const 32) "dir")
                  (data (i32.const 48) "/etc/hostname")
                  (data (i32.const 64) "XY")
                  (data (i32.const 68) "!")
                  (data (i32.const 72) "hello")
                  (data (i32.const 96) "1234567890")
                  (func (export "run")
                    (local $fd i32)
                    (if (i32.eq (call $open (i32.const 16) (i32.const 7) (i32.const 1)) (i32.const -100))
                      (then (call $print (i32.const 96) (i32.const 1))))
                    (if (i32.eq (call $open (i32.const 32) (i32.const 3) (i32.const 1)) (i32.const -104))
                      (then (call $print (i32.const 97) (i32.const 1))))
                    (if (i32.eq (call $open (i32.const 48) (i32.const 13) (i32.const 2)) (i32.const -103))
                      (then (call $print (i32.const 98) (i32.const 1))))
                    (local.set $fd (call $open (i32.const 0) (i32.const 8) (i32.const 3)))
                    (if (i32.ge_s (local.get $fd) (i32.const 0))
                      (then
                        ;; read the whole 5-byte file
                        (if (i32.eq (call $read (local.get $fd) (i32.const 256) (i32.const 5)) (i32.const 5))
                          (then
                            (if (i32.eq (i32.load (i32.const 256)) (i32.load (i32.const 72)))
                              (then
                                (if (i32.eq (i32.load8_u (i32.const 260)) (i32.load8_u (i32.const 76)))
                                  (then (call $print (i32.const 99) (i32.const 1))))))))
                        ;; overwrite in the middle without changing size
                        (if (i32.eq (call $seek (local.get $fd) (i32.const 1) (i32.const 0)) (i32.const 1))
                          (then
                            (if (i32.eq (call $write (local.get $fd) (i32.const 64) (i32.const 2)) (i32.const 2))
                              (then (call $print (i32.const 100) (i32.const 1))))))
                        (if (i32.eq (call $close (local.get $fd)) (i32.const 0))
                          (then (call $print (i32.const 101) (i32.const 1))))
                        ;; closed descriptor -> EBADF
                        (if (i32.eq (call $read (local.get $fd) (i32.const 256) (i32.const 5)) (i32.const -107))
                          (then (call $print (i32.const 102) (i32.const 1))))))
                    ;; append one byte
                    (local.set $fd (call $open (i32.const 0) (i32.const 8) (i32.const 19)))
                    (if (i32.lt_s (local.get $fd) (i32.const 0))
                      (then (return)))
                    ;; APPEND ignores seek: writing at position 0 still goes to EOF
                    (if (i32.ne (call $seek (local.get $fd) (i32.const 0) (i32.const 0)) (i32.const 0))
                      (then (return)))
                    (if (i32.ne (call $write (local.get $fd) (i32.const 68) (i32.const 1)) (i32.const 1))
                      (then (return)))
                    (if (i32.eq (call $close (local.get $fd)) (i32.const 0))
                      (then (call $print (i32.const 103) (i32.const 1))))
                    ;; closing/reading a bogus fd
                    (if (i32.eq (call $close (i32.const 99)) (i32.const -107))
                      (then (call $print (i32.const 104) (i32.const 1))))
                    (if (i32.eq (call $read (i32.const 99) (i32.const 256) (i32.const 1)) (i32.const -107))
                      (then (call $print (i32.const 105) (i32.const 1))))))
                """;
        assertEquals("1234567890", runWat("fd-ex.wat", wat, filesystem));
        assertEquals("hXYlo!", new String(filesystem.readFile("/mnt/ssd/file.txt"), StandardCharsets.UTF_8));
    }

    @Test
    void devInfoExReturnsBinaryStructAndMapsErrors() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        String deviceName = "disk:/mnt/ssd";
        String wat = """
                (module
                  (import "env" "dev_info_ex" (func $info (param i32 i32 i32) (result i32)))
                  (import "env" "dev_ioctl_ex" (func $ioctl (param i32 i32 i32 i32 i32 i32) (result i32)))
                  (import "env" "dev_poll_ex" (func $poll (param i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "12345678")
                  (func (export "run")
                    (if (i32.and
                          (i32.eq (call $info (i32.const 0) (i32.const 512) (i32.const 80)) (i32.const 0))
                          (i32.and
                            (i32.eq (i32.load (i32.const 512)) (i32.const 1))
                            (i32.and
                              (i32.eq (i32.load (i32.const 516)) (i32.const 1))
                              (i32.and
                                (i32.eq (i32.load (i32.const 520)) (i32.const 0))
                                (i32.and
                                  (i32.eq (i32.load (i32.const 524)) (i32.const %d))
                                  (i32.and
                                    (i32.eq (i32.load8_u (i32.const 528)) (i32.const 100))
                                    (i32.eq (i32.load8_u (i32.const 540)) (i32.const 100))))))))
                      (then (call $print (i32.const 0) (i32.const 1))))
                    ;; invalid pointer -> EFAULT
                    (if (i32.eq (call $info (i32.const 0) (i32.const 2147483647) (i32.const 80)) (i32.const -111))
                      (then (call $print (i32.const 1) (i32.const 1))))
                    ;; small buffer -> ERANGE
                    (if (i32.eq (call $info (i32.const 0) (i32.const 512) (i32.const 79)) (i32.const -117))
                      (then (call $print (i32.const 2) (i32.const 1))))
                    ;; missing slot -> ENODEV
                    (if (i32.eq (call $info (i32.const 99) (i32.const 512) (i32.const 80)) (i32.const -114))
                      (then (call $print (i32.const 3) (i32.const 1))))
                    ;; device ERR_UNSUPPORTED (-2) maps to ENOSYS
                    (if (i32.eq (call $ioctl (i32.const 0) (i32.const 999) (i32.const 0) (i32.const 0) (i32.const 512) (i32.const 16)) (i32.const -115))
                      (then (call $print (i32.const 4) (i32.const 1))))
                    ;; no event -> 0
                    (if (i32.eq (call $poll (i32.const 0) (i32.const 512) (i32.const 16)) (i32.const 0))
                      (then (call $print (i32.const 5) (i32.const 1))))
                    ;; missing device -> ENODEV
                    (if (i32.eq (call $poll (i32.const 99) (i32.const 512) (i32.const 16)) (i32.const -114))
                      (then (call $print (i32.const 6) (i32.const 1))))
                    ;; invalid pointer -> EFAULT
                    (if (i32.eq (call $poll (i32.const 0) (i32.const 2147483647) (i32.const 16)) (i32.const -111))
                      (then (call $print (i32.const 7) (i32.const 1))))))
                """.formatted(deviceName.length());
        assertEquals("12345678", runWat("dev-ex.wat", wat, filesystem));
    }

    @Test
    void argvExCopiesArgumentsAndRejectsSmallBufferAndBadIndex() {
        String wat = """
                (module
                  (import "env" "argv_ex" (func $argv (param i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "hello")
                  (data (i32.const 16) "OK\\n")
                  (data (i32.const 32) "FAIL\\n")
                  (func (export "run")
                    ;; argv[1] == "hello"
                    (if (i32.eq (call $argv (i32.const 1) (i32.const 256) (i32.const 16)) (i32.const 5))
                      (then
                        (if (i32.eq (i32.load (i32.const 256)) (i32.load (i32.const 0)))
                          (then (call $print (i32.const 16) (i32.const 3)))
                          (else (call $print (i32.const 32) (i32.const 5)))))
                      (else (call $print (i32.const 32) (i32.const 5))))
                    ;; small buffer -> ERANGE
                    (if (i32.eq (call $argv (i32.const 1) (i32.const 256) (i32.const 4)) (i32.const -117))
                      (then (call $print (i32.const 16) (i32.const 3))))
                    ;; bad index -> EINVAL
                    (if (i32.eq (call $argv (i32.const 99) (i32.const 256) (i32.const 16)) (i32.const -106))
                      (then (call $print (i32.const 16) (i32.const 3))))
                    ;; invalid pointer -> EFAULT
                    (if (i32.eq (call $argv (i32.const 1) (i32.const 2147483647) (i32.const 16)) (i32.const -111))
                      (then (call $print (i32.const 16) (i32.const 3))))
                    ;; negative index -> EINVAL
                    (if (i32.eq (call $argv (i32.const -1) (i32.const 256) (i32.const 16)) (i32.const -106))
                      (then (call $print (i32.const 16) (i32.const 3))))))
                """;
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute("parent.wat",
                wat.getBytes(StandardCharsets.UTF_8), List.of("parent.wat", "hello"), filesystemWith(ComponentType.SSD),
                out::append);
        assertTrue(result.ok(), result.error());
        assertEquals("OK\nOK\nOK\nOK\nOK\n", out.toString());
    }

    @Test
    void sysExecExReturnsEfaultWhenArgStringHitsMemoryEnd() {
        String wat = """
                (module
                  (import "env" "sys_exec_ex" (func $exec (param i32 i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "missing.wat")
                  (data (i32.const 128) "OK\\n")
                  ;; argv array at 256: one pointer to 65436 (0x0000ff9c), little-endian
                  (data (i32.const 256) "\\9c\\ff\\00\\00")
                  ;; 100 bytes at the very end of the 64 KiB page, without a NUL terminator
                  (data (i32.const 65436) "%s")
                  (func (export "run")
                    (if (i32.eq (call $exec (i32.const 0) (i32.const 11) (i32.const 256) (i32.const 1)) (i32.const -111))
                      (then (call $print (i32.const 128) (i32.const 3))))))
                """.formatted("a".repeat(100));
        assertEquals("OK\n", runWat("argv-eof.wat", wat, filesystemWith(ComponentType.SSD)));
    }

    @Test
    void sysExecExReturnsTypedResultsAndEnforcesLimits() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        filesystem.writeFile("child.wat", """
                (module
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "CHILD\\n")
                  (func (export "run") (call $print (i32.const 0) (i32.const 6))))
                """.getBytes(StandardCharsets.UTF_8));
        filesystem.writeFile("bad.wat", "(module (func (export \"run\") unreachable))"
                .getBytes(StandardCharsets.UTF_8));
        String hugeArg = "a".repeat(HostAbi.MAX_ARGV_BYTES + 1);
        String wat = """
                (module
                  (import "env" "sys_exec_ex" (func $exec (param i32 i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "child.wat")
                  (data (i32.const 16) "missing.wat")
                  (data (i32.const 32) "bad.wat")
                  (data (i32.const 64) "1234567")
                  (data (i32.const 256) "\\00\\02\\00\\00")
                  (data (i32.const 512) "%s")
                  (func (export "run")
                    ;; success (argc == 0)
                    (if (i32.eq (call $exec (i32.const 0) (i32.const 9) (i32.const 0) (i32.const 0)) (i32.const 0))
                      (then (call $print (i32.const 64) (i32.const 1))))
                    ;; missing program -> ENOENT
                    (if (i32.eq (call $exec (i32.const 16) (i32.const 11) (i32.const 0) (i32.const 0)) (i32.const -100))
                      (then (call $print (i32.const 65) (i32.const 1))))
                    ;; child failure -> EIO
                    (if (i32.eq (call $exec (i32.const 32) (i32.const 7) (i32.const 0) (i32.const 0)) (i32.const -113))
                      (then (call $print (i32.const 66) (i32.const 1))))
                    ;; argc limit -> E2BIG
                    (if (i32.eq (call $exec (i32.const 0) (i32.const 9) (i32.const 0) (i32.const 33)) (i32.const -116))
                      (then (call $print (i32.const 67) (i32.const 1))))
                    ;; invalid guest path pointer -> EFAULT
                    (if (i32.eq (call $exec (i32.const 2147483647) (i32.const 1) (i32.const 0) (i32.const 0)) (i32.const -111))
                      (then (call $print (i32.const 68) (i32.const 1))))
                    ;; one argv entry longer than MAX_ARGV_BYTES -> E2BIG
                    (if (i32.eq (call $exec (i32.const 0) (i32.const 9) (i32.const 256) (i32.const 1)) (i32.const -116))
                      (then (call $print (i32.const 69) (i32.const 1))))
                    ;; negative argc -> EINVAL
                    (if (i32.eq (call $exec (i32.const 0) (i32.const 9) (i32.const 0) (i32.const -1)) (i32.const -106))
                      (then (call $print (i32.const 70) (i32.const 1))))))
                """.formatted(hugeArg);
        String output = runWat("exec.wat", wat, filesystem);
        assertEquals("CHILD\n1234567", output);
    }

    @Test
    void sysExecExCtrlCReturnsEintrToParentWithoutKillingOs() throws Exception {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        filesystem.writeFile("spin.wat", """
                (module
                  (import "env" "fs_write" (func $write (param i32 i32 i32 i32) (result i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "started.txt")
                  (data (i32.const 32) "x")
                  (func (export "run")
                    (drop (call $write (i32.const 0) (i32.const 11) (i32.const 32) (i32.const 1)))
                    (loop $l (br $l))))
                """.getBytes(StandardCharsets.UTF_8));
        String parent = """
                (module
                  (import "env" "sys_exec_ex" (func $exec (param i32 i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "spin.wat")
                  (data (i32.const 16) "EINTR\\n")
                  (data (i32.const 32) "FAIL\\n")
                  (func (export "run")
                    (if (i32.eq (call $exec (i32.const 0) (i32.const 8) (i32.const 0) (i32.const 0)) (i32.const -110))
                      (then (call $print (i32.const 16) (i32.const 6)))
                      (else (call $print (i32.const 32) (i32.const 5))))))
                """;
        ExecutionSession session = new ExecutionSession(5000, null);
        StringBuilder out = new StringBuilder();
        AtomicReference<ComputerRuntime.RunResult> result = new AtomicReference<>();
        Thread worker = new Thread(() -> result.set(ComputerRuntime.execute("parent.wat",
                parent.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append,
                ComputerRuntime.ExecutionLimits.defaults(), new RunGuard(), List.of(), session)),
                "host-abi-ctrl-c-test");
        worker.setDaemon(true);
        worker.start();
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline && !filesystem.exists("/mnt/ssd/started.txt")) {
            Thread.sleep(10L);
        }
        assertTrue(filesystem.exists("/mnt/ssd/started.txt"), "child never started");
        assertTrue(session.interrupt(), "expected an active child to interrupt");
        worker.join(5000L);
        assertFalse(worker.isAlive(), "parent did not resume after child interrupt");
        assertNotNull(result.get());
        assertTrue(result.get().ok(), "parent must survive: " + result.get());
        assertEquals("EINTR\n", out.toString());
        session.close();
    }

    @Test
    void sysExecExChildWatchdogReturnsEtimeoutToParent() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        filesystem.writeFile("spin.wat",
                "(module (func (export \"run\") (loop $l (br $l))))".getBytes(StandardCharsets.UTF_8));
        String parent = """
                (module
                  (import "env" "sys_exec_ex" (func $exec (param i32 i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "spin.wat")
                  (data (i32.const 16) "TIMEOUT\\n")
                  (data (i32.const 32) "FAIL\\n")
                  (func (export "run")
                    (if (i32.eq (call $exec (i32.const 0) (i32.const 8) (i32.const 0) (i32.const 0)) (i32.const -118))
                      (then (call $print (i32.const 16) (i32.const 8)))
                      (else (call $print (i32.const 32) (i32.const 5))))))
                """;
        try (ExecutionSession session = new ExecutionSession(150, null)) {
            StringBuilder out = new StringBuilder();
            ComputerRuntime.RunResult result = ComputerRuntime.execute("parent.wat",
                    parent.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append,
                    ComputerRuntime.ExecutionLimits.defaults(), new RunGuard(), List.of(), session);
            assertTrue(result.ok(), "parent must survive child watchdog: " + result);
            assertEquals("TIMEOUT\n", out.toString());
        }
    }

    @Test
    void topLevelInterruptIsDeliveredAsEvInterruptEvent() throws Exception {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        String wat = """
                (module
                  (import "env" "fs_write" (func $write (param i32 i32 i32 i32) (result i32)))
                  (import "env" "ev_pull" (func $pull (param i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "ready.txt")
                  (data (i32.const 16) "x")
                  (data (i32.const 32) "INT\\n")
                  (func (export "run")
                    (drop (call $write (i32.const 0) (i32.const 9) (i32.const 16) (i32.const 1)))
                    (loop $l
                      (if (i32.eq (call $pull (i32.const 1000) (i32.const 256) (i32.const 64)) (i32.const 8))
                        (then
                          (if (i32.eq (i32.load (i32.const 256)) (i32.const 6))
                            (then
                              (call $print (i32.const 32) (i32.const 4))
                              (return)))))
                      (br $l))))
                """;
        ExecutionSession session = new ExecutionSession(5000, null);
        // Overflow the shared FIFO before the interrupt: the pending interrupt flag must
        // still be delivered ahead of the queued input.
        for (int i = 0; i < 1500; i++) {
            session.events().pushChar('x');
        }
        StringBuilder out = new StringBuilder();
        AtomicReference<ComputerRuntime.RunResult> result = new AtomicReference<>();
        Thread worker = new Thread(() -> result.set(ComputerRuntime.execute("interrupt.wat",
                wat.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append,
                ComputerRuntime.ExecutionLimits.defaults(), new RunGuard(), List.of(), session)),
                "host-abi-interrupt-event-test");
        worker.setDaemon(true);
        worker.start();
        long deadline = System.currentTimeMillis() + 5000L;
        while (System.currentTimeMillis() < deadline && !filesystem.exists("/mnt/ssd/ready.txt")) {
            Thread.sleep(10L);
        }
        assertTrue(filesystem.exists("/mnt/ssd/ready.txt"), "guest never reached ev_pull");
        assertFalse(session.interrupt(), "top-level interrupt is delivered as an event");
        worker.join(5000L);
        assertFalse(worker.isAlive(), "ev_pull did not wake up on EV_INTERRUPT");
        assertNotNull(result.get());
        assertTrue(result.get().ok(), result.get().toString());
        assertEquals("INT\n", out.toString());
        session.close();
    }

    @Test
    void watchdogStopsCpuSpinButCooperativeSleepAndEvPullResetIt() {
        try (ExecutionSession spinSession = new ExecutionSession(150, null)) {
            String spin = "(module (func (export \"run\") (loop $l (br $l))))";
            ComputerRuntime.RunResult result = ComputerRuntime.execute("spin.wat",
                    spin.getBytes(StandardCharsets.UTF_8), List.of(), filesystemWith(ComponentType.SSD),
                    text -> {
                    }, ComputerRuntime.ExecutionLimits.defaults(), new RunGuard(), List.of(), spinSession);
            assertFalse(result.ok());
            assertTrue(result.interrupted());
            assertTrue(result.timedOut(), "watchdog must report TIMED_OUT, got " + result);
        }

        try (ExecutionSession cooperativeSession = new ExecutionSession(150, null)) {
            String cooperative = """
                    (module
                      (import "env" "sleep_ms" (func $sleep (param i32) (result i32)))
                      (import "env" "ev_pull" (func $pull (param i32 i32 i32) (result i32)))
                      (import "env" "print" (func $print (param i32 i32)))
                      (memory (export "memory") 1)
                      (data (i32.const 0) "DONE\\n")
                      (func (export "run")
                        (local $i i32)
                        (loop $l
                          (drop (call $sleep (i32.const 30)))
                          (local.set $i (i32.add (local.get $i) (i32.const 1)))
                          (br_if $l (i32.lt_u (local.get $i) (i32.const 5))))
                        (local.set $i (i32.const 0))
                        (loop $l2
                          (drop (call $pull (i32.const 30) (i32.const 256) (i32.const 64)))
                          (local.set $i (i32.add (local.get $i) (i32.const 1)))
                          (br_if $l2 (i32.lt_u (local.get $i) (i32.const 5))))
                        (call $print (i32.const 0) (i32.const 5))))
                    """;
            StringBuilder out = new StringBuilder();
            ComputerRuntime.RunResult result = ComputerRuntime.execute("cooperative.wat",
                    cooperative.getBytes(StandardCharsets.UTF_8), List.of(), filesystemWith(ComponentType.SSD),
                    out::append, ComputerRuntime.ExecutionLimits.defaults(), new RunGuard(), List.of(),
                    cooperativeSession);
            assertTrue(result.ok(), "cooperative program was stopped: " + result);
            assertEquals("DONE\n", out.toString());
        }

        try (ExecutionSession busySession = new ExecutionSession(150, null)) {
            String busy = """
                    (module
                      (import "env" "ev_pull" (func $pull (param i32 i32 i32) (result i32)))
                      (memory (export "memory") 1)
                      (func (export "run")
                        (loop $l
                          (drop (call $pull (i32.const 0) (i32.const 256) (i32.const 64)))
                          (br $l))))
                    """;
            ComputerRuntime.RunResult result = ComputerRuntime.execute("busy.wat",
                    busy.getBytes(StandardCharsets.UTF_8), List.of(), filesystemWith(ComponentType.SSD),
                    text -> {
                    }, ComputerRuntime.ExecutionLimits.defaults(), new RunGuard(), List.of(), busySession);
            assertTrue(result.timedOut(), "ev_pull(0) must not reset the watchdog, got " + result);
        }
    }

    @Test
    void readdirRenameUnlinkAndCwdEx() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        filesystem.mkdir("dir", false);
        filesystem.mkdir("dir/sub", false);
        filesystem.writeFile("dir/a.txt", "A".getBytes(StandardCharsets.UTF_8));
        filesystem.writeFile("dir/b.txt", "BB".getBytes(StandardCharsets.UTF_8));
        filesystem.writeFile("file.txt", "hello".getBytes(StandardCharsets.UTF_8));
        String wat = """
                (module
                  (import "env" "fs_readdir_ex" (func $readdir (param i32 i32 i32 i32) (result i32)))
                  (import "env" "fs_rename_ex" (func $rename (param i32 i32 i32 i32) (result i32)))
                  (import "env" "fs_unlink_ex" (func $unlink (param i32 i32) (result i32)))
                  (import "env" "cwd_get_ex" (func $cwd_get (param i32 i32) (result i32)))
                  (import "env" "cwd_set_ex" (func $cwd_set (param i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "dir")
                  (data (i32.const 16) "file.txt")
                  (data (i32.const 32) "missing")
                  (data (i32.const 48) "/tmp")
                  (data (i32.const 64) "/mnt/ssd")
                  (data (i32.const 80) "renamed.txt")
                  (data (i32.const 96) "1234567")
                  (func (export "run")
                    (local $n i32)
                    ;; list dir: "a.txt\\nb.txt\\n"
                    (local.set $n (call $readdir (i32.const 0) (i32.const 3) (i32.const 512) (i32.const 64)))
                    (call $print (i32.const 512) (local.get $n))
                    ;; small buffer -> ERANGE
                    (if (i32.eq (call $readdir (i32.const 0) (i32.const 3) (i32.const 512) (i32.const 4)) (i32.const -117))
                      (then (call $print (i32.const 96) (i32.const 1))))
                    ;; a file is not a directory -> ENOTDIR
                    (if (i32.eq (call $readdir (i32.const 16) (i32.const 8) (i32.const 512) (i32.const 64)) (i32.const -105))
                      (then (call $print (i32.const 97) (i32.const 1))))
                    ;; missing path -> ENOENT
                    (if (i32.eq (call $readdir (i32.const 32) (i32.const 7) (i32.const 512) (i32.const 64)) (i32.const -100))
                      (then (call $print (i32.const 98) (i32.const 1))))
                    ;; cwd read, change and restore
                    (local.set $n (call $cwd_get (i32.const 512) (i32.const 64)))
                    (call $print (i32.const 512) (local.get $n))
                    (if (i32.eq (call $cwd_set (i32.const 48) (i32.const 4)) (i32.const 0))
                      (then
                        (local.set $n (call $cwd_get (i32.const 512) (i32.const 64)))
                        (call $print (i32.const 512) (local.get $n))
                        (call $print (i32.const 99) (i32.const 1))))
                    (drop (call $cwd_set (i32.const 64) (i32.const 8)))
                    ;; rename, unlink the renamed file, then refuse to unlink a non-empty directory
                    (if (i32.eq (call $rename (i32.const 16) (i32.const 8) (i32.const 80) (i32.const 11)) (i32.const 0))
                      (then (call $print (i32.const 100) (i32.const 1))))
                    (if (i32.eq (call $unlink (i32.const 80) (i32.const 11)) (i32.const 0))
                      (then (call $print (i32.const 101) (i32.const 1))))
                    (if (i32.eq (call $unlink (i32.const 0) (i32.const 3)) (i32.const -112))
                      (then (call $print (i32.const 102) (i32.const 1))))))
                """;
        String output = runWat("readdir.wat", wat, filesystem);
        assertEquals("a.txt\nb.txt\nsub/\n123/mnt/ssd/tmp4567", output);
        assertEquals("/mnt/ssd", filesystem.cwd());
        assertFalse(filesystem.exists("/mnt/ssd/file.txt"));
        assertFalse(filesystem.exists("/mnt/ssd/renamed.txt"));
        assertTrue(filesystem.isFile("/mnt/ssd/dir/a.txt"));
        assertTrue(filesystem.isFile("/mnt/ssd/dir/b.txt"));
        assertTrue(filesystem.isDirectory("/mnt/ssd/dir/sub"));
    }

    @Test
    void fsOpenExRejectsInvalidFlags() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        filesystem.writeFile("file.txt", "hello".getBytes(StandardCharsets.UTF_8));
        String wat = """
                (module
                  (import "env" "fs_open_ex" (func $open (param i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "file.txt")
                  (data (i32.const 16) "12345")
                  (func (export "run")
                    ;; flags == 0
                    (if (i32.eq (call $open (i32.const 0) (i32.const 8) (i32.const 0)) (i32.const -106))
                      (then (call $print (i32.const 16) (i32.const 1))))
                    ;; unknown bit 0x20
                    (if (i32.eq (call $open (i32.const 0) (i32.const 8) (i32.const 32)) (i32.const -106))
                      (then (call $print (i32.const 17) (i32.const 1))))
                    ;; CREATE without WRITE
                    (if (i32.eq (call $open (i32.const 0) (i32.const 8) (i32.const 5)) (i32.const -106))
                      (then (call $print (i32.const 18) (i32.const 1))))
                    ;; TRUNC without WRITE
                    (if (i32.eq (call $open (i32.const 0) (i32.const 8) (i32.const 9)) (i32.const -106))
                      (then (call $print (i32.const 19) (i32.const 1))))
                    ;; valid READ
                    (if (i32.ge_s (call $open (i32.const 0) (i32.const 8) (i32.const 1)) (i32.const 0))
                      (then (call $print (i32.const 20) (i32.const 1))))))
                """;
        assertEquals("12345", runWat("flags.wat", wat, filesystem));
    }

    @Test
    void fsSeekExRejectsNegativePositionAndAllowsSeekingPastEof() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        filesystem.writeFile("file.txt", "abc".getBytes(StandardCharsets.UTF_8));
        String wat = """
                (module
                  (import "env" "fs_open_ex" (func $open (param i32 i32 i32) (result i32)))
                  (import "env" "fd_write_ex" (func $write (param i32 i32 i32) (result i32)))
                  (import "env" "fs_seek_ex" (func $seek (param i32 i32 i32) (result i32)))
                  (import "env" "fd_close_ex" (func $close (param i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "file.txt")
                  (data (i32.const 16) "z")
                  (data (i32.const 32) "12")
                  (func (export "run")
                    (local $fd i32)
                    (local.set $fd (call $open (i32.const 0) (i32.const 8) (i32.const 3)))
                    ;; negative absolute seek -> EINVAL
                    (if (i32.eq (call $seek (local.get $fd) (i32.const -1) (i32.const 0)) (i32.const -106))
                      (then (call $print (i32.const 32) (i32.const 1))))
                    ;; seek past EOF is allowed; a write there zero-fills the gap
                    (if (i32.eq (call $seek (local.get $fd) (i32.const 10) (i32.const 0)) (i32.const 10))
                      (then
                        (if (i32.eq (call $write (local.get $fd) (i32.const 16) (i32.const 1)) (i32.const 1))
                          (then (call $print (i32.const 33) (i32.const 1))))))
                    (drop (call $close (local.get $fd)))))
                """;
        assertEquals("12", runWat("seek-ex.wat", wat, filesystem));
        byte[] data = filesystem.readFile("/mnt/ssd/file.txt");
        assertNotNull(data);
        assertEquals(11, data.length);
        assertArrayEquals(new byte[]{'a', 'b', 'c'}, java.util.Arrays.copyOf(data, 3));
        for (int i = 3; i < 10; i++) {
            assertEquals(0, data[i], "gap byte " + i);
        }
        assertEquals('z', data[10]);
    }

    @Test
    void sysExecExPassesArgvPointerArray() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        filesystem.writeFile("echoarg.wat", """
                (module
                  (import "env" "argv_ex" (func $argv (param i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (func (export "run")
                    (local $n i32)
                    (local.set $n (call $argv (i32.const 0) (i32.const 256) (i32.const 64)))
                    (call $print (i32.const 256) (local.get $n))))
                """.getBytes(StandardCharsets.UTF_8));
        String parent = """
                (module
                  (import "env" "sys_exec_ex" (func $exec (param i32 i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "echoarg.wat")
                  (data (i32.const 16) "hello\\00")
                  (data (i32.const 32) "\\10\\00\\00\\00")
                  (data (i32.const 48) "OK\\n")
                  (func (export "run")
                    (if (i32.eq (call $exec (i32.const 0) (i32.const 11) (i32.const 32) (i32.const 1)) (i32.const 0))
                      (then (call $print (i32.const 48) (i32.const 3))))))
                """;
        assertEquals("helloOK\n", runWat("argv-exec.wat", parent, filesystem));
    }

    @Test
    void sysExecExClosesDescriptorsOwnedByFailedChild() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        filesystem.writeFile("child.wat", """
                (module
                  (import "env" "fs_open_ex" (func $open (param i32 i32 i32) (result i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "leak.bin")
                  (func (export "run")
                    (drop (call $open (i32.const 0) (i32.const 8) (i32.const 7)))
                    (unreachable)))
                """.getBytes(StandardCharsets.UTF_8));
        String parent = """
                (module
                  (import "env" "sys_exec_ex" (func $exec (param i32 i32 i32 i32) (result i32)))
                  (import "env" "fs_open_ex" (func $open (param i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "child.wat")
                  (data (i32.const 16) "fd.bin")
                  (data (i32.const 32) "OK\\n")
                  (data (i32.const 48) "FAIL\\n")
                  (func (export "run")
                    (local $i i32)
                    (local $fd i32)
                    (if (i32.ne (call $exec (i32.const 0) (i32.const 9) (i32.const 0) (i32.const 0)) (i32.const -113))
                      (then (call $print (i32.const 48) (i32.const 5)) (return)))
                    (loop $l
                      (local.set $fd (call $open (i32.const 16) (i32.const 6) (i32.const 7)))
                      (if (i32.lt_s (local.get $fd) (i32.const 0))
                        (then (call $print (i32.const 48) (i32.const 5)) (return)))
                      (local.set $i (i32.add (local.get $i) (i32.const 1)))
                      (br_if $l (i32.lt_u (local.get $i) (i32.const 64))))
                    (call $print (i32.const 32) (i32.const 3))))
                """;
        assertEquals("OK\n", runWat("leak.wat", parent, filesystem));
    }

    @Test
    void devInfoExTruncatesNameAtUtf8BoundaryAndPrioritizesBufferErrors() {
        ComputerFilesystem filesystem = filesystemWith();
        NamedDevice device = new NamedDevice("a" + "ж".repeat(40));
        String wat = """
                (module
                  (import "env" "dev_info_ex" (func $info (param i32 i32 i32) (result i32)))
                  (import "env" "dev_poll_ex" (func $poll (param i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "123")
                  (func (export "run")
                    (if (i32.ne (call $info (i32.const 0) (i32.const 512) (i32.const 80)) (i32.const 0))
                      (then (return)))
                    (if (i32.ne (i32.load (i32.const 512)) (i32.const 99)) (then (return)))
                    (if (i32.ne (i32.load (i32.const 516)) (i32.const 7)) (then (return)))
                    (if (i32.ne (i32.load (i32.const 520)) (i32.const 3)) (then (return)))
                    (if (i32.ne (i32.load (i32.const 524)) (i32.const 63)) (then (return)))
                    (if (i32.ne (i32.load8_u (i32.const 528)) (i32.const 97)) (then (return)))
                    (if (i32.ne (i32.load8_u (i32.const 590)) (i32.const 182)) (then (return)))
                    (call $print (i32.const 0) (i32.const 1))
                    ;; buffer validation (ERANGE) happens before slot lookup (ENODEV)
                    (if (i32.eq (call $info (i32.const 99) (i32.const 512) (i32.const 79)) (i32.const -117))
                      (then (call $print (i32.const 1) (i32.const 1))))
                    ;; guest memory validation (EFAULT) happens before slot lookup
                    (if (i32.eq (call $poll (i32.const 99) (i32.const 2147483647) (i32.const 16)) (i32.const -111))
                      (then (call $print (i32.const 2) (i32.const 1))))))
                """;
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute("utf8name.wat",
                wat.getBytes(StandardCharsets.UTF_8), List.of(), filesystem, out::append,
                ComputerRuntime.ExecutionLimits.defaults(), new RunGuard(), List.of(device));
        assertTrue(result.ok(), result.error());
        assertEquals("123", out.toString());
    }

    @Test
    void sysCompileWatExNulTerminatesErrorTextAndAllowsZeroErrorCapacity() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        filesystem.writeFile("bad.wat", "(module".getBytes(StandardCharsets.UTF_8));
        String wat = """
                (module
                  (import "env" "sys_compile_wat_ex" (func $compile (param i32 i32 i32 i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "bad.wat")
                  (data (i32.const 16) "out.wasm")
                  (data (i32.const 40) "1")
                  (func (export "run")
                    ;; err_cap == 0 skips the error buffer entirely, even with a bogus err_ptr
                    (if (i32.eq (call $compile (i32.const 0) (i32.const 7) (i32.const 16) (i32.const 8)
                                        (i32.const 2147483647) (i32.const 0)) (i32.const -106))
                      (then (call $print (i32.const 40) (i32.const 1))))
                    ;; 32-byte error buffer receives truncated UTF-8 + NUL + zero padding
                    (drop (call $compile (i32.const 0) (i32.const 7) (i32.const 16) (i32.const 8)
                                  (i32.const 128) (i32.const 32)))
                    (call $print (i32.const 128) (i32.const 32))))
                """;
        String output = runWat("compile-error.wat", wat, filesystem);
        assertTrue(output.startsWith("1"), output);
        String raw = output.substring(1);
        assertEquals(32, raw.length(), "error buffer must be printed in full");
        int nul = raw.indexOf('\0');
        assertTrue(nul > 0, "error text must be non-empty and NUL-terminated");
        for (int i = nul; i < raw.length(); i++) {
            assertEquals('\0', raw.charAt(i), "bytes after the terminator must stay zero at " + i);
        }
    }

    @Test
    void sysCompileWatExCompilesAndReportsErrors() {
        ComputerFilesystem filesystem = filesystemWith(ComponentType.SSD);
        filesystem.writeFile("src.wat", "(module (func (export \"run\")))".getBytes(StandardCharsets.UTF_8));
        filesystem.writeFile("bad.wat", "(module".getBytes(StandardCharsets.UTF_8));
        String wat = """
                (module
                  (import "env" "sys_compile_wat_ex" (func $compile (param i32 i32 i32 i32 i32 i32) (result i32)))
                  (import "env" "print" (func $print (param i32 i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "src.wat")
                  (data (i32.const 16) "out.wasm")
                  (data (i32.const 32) "bad.wat")
                  (data (i32.const 48) "missing.wat")
                  (data (i32.const 64) "12")
                  (func (export "run")
                    (if (i32.eq (call $compile (i32.const 0) (i32.const 7) (i32.const 16) (i32.const 8) (i32.const 512) (i32.const 128)) (i32.const 0))
                      (then (call $print (i32.const 64) (i32.const 1))))
                    (if (i32.eq (call $compile (i32.const 32) (i32.const 7) (i32.const 16) (i32.const 8) (i32.const 512) (i32.const 128)) (i32.const -106))
                      (then (call $print (i32.const 65) (i32.const 1))))))
                """;
        assertEquals("12", runWat("compile.wat", wat, filesystem));
        byte[] compiled = filesystem.readFile("/mnt/ssd/out.wasm");
        assertNotNull(compiled);
        assertArrayEquals(new byte[]{0, 'a', 's', 'm'}, java.util.Arrays.copyOf(compiled, 4));
    }

    private static final class NamedDevice implements PeripheralDevice {
        private final String name;

        private NamedDevice(String name) {
            this.name = name;
        }

        @Override
        public int typeId() {
            return 99;
        }

        @Override
        public String name() {
            return name;
        }

        @Override
        public int abiVersion() {
            return 7;
        }

        @Override
        public int status() {
            return 3;
        }

        @Override
        public int ioctl(int cmd, byte[] request, byte[] response) {
            return ERR_UNSUPPORTED;
        }

        @Override
        public int poll(byte[] out) {
            return 0;
        }
    }
}
