package com.example.wasmtest.computer;

import com.dylibso.chicory.wabt.Wat2Wasm;
import com.example.wasmtest.component.ComponentType;
import com.example.wasmtest.i18n.ModLang;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stage 3: the BusyBox-style /mnt/bios/core.wasm binary running on the real Chicory
 * runtime — boot/autostart, shell builtins, ./ execution, base64, wat2wasm, dev bus,
 * and honest "no bootable BIOS" detection.
 */
class Stage3Test {
    private static ComputerFilesystem computerWithBios() {
        ComputerFilesystem filesystem = new ComputerFilesystem();
        VirtualFileSystem biosFs = DriveStorage.loadFromBlob(null, ComponentType.BIOS_FLASH_DRIVE);
        VirtualFileSystem ssdFs = new VirtualFileSystem(MountedDrive.capacityFor(ComponentType.SSD));
        List<MountedDrive> drives = new ArrayList<>();
        drives.add(new MountedDrive(ComputerCaseBlockEntity.SLOT_SSD, ComponentType.SSD, ssdFs));
        drives.add(new MountedDrive(ComputerCaseBlockEntity.SLOT_FLASH, ComponentType.BIOS_FLASH_DRIVE, biosFs));
        filesystem.setDrives(drives);
        filesystem.setCwd(filesystem.homePath());
        return filesystem;
    }

    private static byte[] coreBytes(ComputerFilesystem filesystem) {
        ComputerFilesystem.BiosBoot boot = filesystem.findBiosBoot();
        assertNotNull(boot, "BIOS flash must contain boot firmware");
        assertTrue(boot.coreWasm(), "fresh BIOS flash must boot core.wasm");
        return boot.code();
    }

    private static String runCore(ComputerFilesystem filesystem, String... args) {
        StringBuilder out = new StringBuilder();
        ComputerRuntime.RunResult result = ComputerRuntime.execute("core.wasm", coreBytes(filesystem),
                List.of(args), filesystem, out::append);
        assertTrue(result.ok(), "core.wasm " + List.of(args) + " failed: " + result.error());
        return out.toString();
    }

    private static String sh(ComputerFilesystem filesystem, String line) {
        return runCore(filesystem, "sh", line);
    }

    private static String printProgram(String marker) {
        int len = marker.getBytes(StandardCharsets.UTF_8).length;
        return "(module (import \"env\" \"print\" (func $print (param i32 i32)))"
                + " (memory (export \"memory\") 1)"
                + " (data (i32.const 0) \"" + marker.replace("\n", "\\n") + "\")"
                + " (func (export \"run\") (call $print (i32.const 0) (i32.const " + len + "))))";
    }

    private static void writeText(ComputerFilesystem filesystem, String path, String text) {
        assertNull(filesystem.writeFile(path, text.getBytes(StandardCharsets.UTF_8)), path);
    }

    @Test
    void biosFlashDefaultsToCoreWasm() {
        ComputerFilesystem filesystem = computerWithBios();
        ComputerFilesystem.BiosBoot boot = filesystem.findBiosBoot();
        assertNotNull(boot);
        assertEquals("core.wasm", boot.fileName());
        assertTrue(boot.coreWasm());
        assertTrue(EditorLimits.hasWasmMagic(boot.code()));
        assertTrue(boot.code().length > 1_000 && boot.code().length < VirtualFileSystem.BIOS_FLASH_CAPACITY,
                "core.wasm must fit the BIOS flash with room to spare, was " + boot.code().length);
        assertEquals(Rom.core().length, boot.code().length);
    }

    @Test
    void bootWithoutAutostartPrintsBanner() {
        String output = runCore(computerWithBios(), "boot");
        assertTrue(output.contains("OpenWASM BIOS"), output);
        assertTrue(output.contains("core.wasm"), output);
        assertTrue(output.contains("No autostart"), output);
    }

    @Test
    void bootAutostartsSsdBootWasm() {
        ComputerFilesystem filesystem = computerWithBios();
        writeText(filesystem, "/mnt/ssd/boot.wasm", printProgram("AUTOSTART\n"));
        String output = runCore(filesystem, "boot");
        assertTrue(output.contains("Autostart: /mnt/ssd/boot.wasm"), output);
        assertTrue(output.contains("AUTOSTART\n"), output);
    }

    @Test
    void missingBiosFirmwareIsDetectedHonestly() {
        ComputerFilesystem noBios = new ComputerFilesystem();
        List<MountedDrive> drives = new ArrayList<>();
        drives.add(new MountedDrive(ComputerCaseBlockEntity.SLOT_SSD, ComponentType.SSD,
                new VirtualFileSystem(MountedDrive.capacityFor(ComponentType.SSD))));
        noBios.setDrives(drives);
        assertNull(noBios.findBiosBoot(), "no BIOS flash means no boot firmware");

        ComputerFilesystem emptyBios = new ComputerFilesystem();
        List<MountedDrive> emptyDrives = new ArrayList<>();
        emptyDrives.add(new MountedDrive(ComputerCaseBlockEntity.SLOT_FLASH, ComponentType.BIOS_FLASH_DRIVE,
                new VirtualFileSystem(MountedDrive.capacityFor(ComponentType.BIOS_FLASH_DRIVE))));
        emptyBios.setDrives(emptyDrives);
        assertNull(emptyBios.findBiosBoot(), "blank BIOS flash has no firmware");

        // Legacy drives with only boot.wat still boot (compatibility).
        ComputerFilesystem legacy = new ComputerFilesystem();
        VirtualFileSystem legacyBios = new VirtualFileSystem(MountedDrive.capacityFor(ComponentType.BIOS_FLASH_DRIVE));
        assertNull(legacyBios.writeFile("/boot.wat", Rom.boot()));
        List<MountedDrive> legacyDrives = new ArrayList<>();
        legacyDrives.add(new MountedDrive(ComputerCaseBlockEntity.SLOT_FLASH, ComponentType.BIOS_FLASH_DRIVE, legacyBios));
        legacy.setDrives(legacyDrives);
        ComputerFilesystem.BiosBoot legacyBoot = legacy.findBiosBoot();
        assertNotNull(legacyBoot);
        assertFalse(legacyBoot.coreWasm());
        assertEquals("boot.wat", legacyBoot.fileName());

        assertTrue(ModLang.tr("terminal.wasmtest.boot.missing_bios").contains("No bootable BIOS"),
                ModLang.tr("terminal.wasmtest.boot.missing_bios"));
    }

    @Test
    void shellFileWorkflow() {
        ComputerFilesystem filesystem = computerWithBios();
        sh(filesystem, "mkdir demo");
        assertTrue(filesystem.isDirectory("/mnt/ssd/demo"));

        sh(filesystem, "echo hello core > demo/msg.txt");
        assertEquals("hello core\n",
                new String(filesystem.readFile("/mnt/ssd/demo/msg.txt"), StandardCharsets.UTF_8));
        assertTrue(sh(filesystem, "cat demo/msg.txt").contains("hello core"));

        sh(filesystem, "cp demo/msg.txt demo/copy.txt");
        assertTrue(sh(filesystem, "cat demo/copy.txt").contains("hello core"));

        sh(filesystem, "mv demo/copy.txt demo/moved.txt");
        assertFalse(filesystem.exists("/mnt/ssd/demo/copy.txt"));
        assertTrue(filesystem.isFile("/mnt/ssd/demo/moved.txt"));
        assertTrue(sh(filesystem, "ls demo").contains("moved.txt"));

        sh(filesystem, "rm demo/moved.txt");
        assertFalse(filesystem.exists("/mnt/ssd/demo/moved.txt"));
        sh(filesystem, "rm demo/msg.txt");
        sh(filesystem, "rm -r demo");
        assertFalse(filesystem.isDirectory("/mnt/ssd/demo"));

        assertEquals("plain words\n", sh(filesystem, "echo plain words"));
    }

    @Test
    void cdPwdAndRelativeExecution() {
        ComputerFilesystem filesystem = computerWithBios();
        assertNull(filesystem.mkdir("/mnt/ssd/sub", true));
        writeText(filesystem, "/mnt/ssd/sub/prog.wat", printProgram("DOWN\n"));
        writeText(filesystem, "/mnt/ssd/local.wat", printProgram("LOCAL\n"));

        sh(filesystem, "cd sub");
        assertEquals("/mnt/ssd/sub\n", sh(filesystem, "pwd"));
        assertEquals("DOWN\n", sh(filesystem, "./prog.wat"));
        assertEquals("LOCAL\n", sh(filesystem, "../local.wat"));
        assertEquals("LOCAL\n", sh(filesystem, "/mnt/ssd/local.wat"));

        sh(filesystem, "cd ..");
        assertEquals("/mnt/ssd\n", sh(filesystem, "pwd"));
    }

    @Test
    void base64DecodeWritesMiniWasmAndRunsIt() {
        ComputerFilesystem filesystem = computerWithBios();
        byte[] wasm = Wat2Wasm.parse(printProgram("B64OK\n"));
        String encoded = Base64.getEncoder().encodeToString(wasm);
        writeText(filesystem, "/mnt/ssd/prog.b64", encoded);

        sh(filesystem, "base64 -d prog.b64 prog.wasm");
        assertArrayEquals(wasm, filesystem.readFile("/mnt/ssd/prog.wasm"));
        assertEquals("B64OK\n", sh(filesystem, "./prog.wasm"));
        assertEquals(encoded, sh(filesystem, "base64 prog.wasm").trim());
    }

    @Test
    void wat2wasmValidAndBroken() {
        ComputerFilesystem filesystem = computerWithBios();
        writeText(filesystem, "/mnt/ssd/good.wat", printProgram("W2W\n"));
        sh(filesystem, "wat2wasm good.wat good.wasm");
        byte[] compiled = filesystem.readFile("/mnt/ssd/good.wasm");
        assertNotNull(compiled);
        assertTrue(EditorLimits.hasWasmMagic(compiled));
        assertEquals("W2W\n", sh(filesystem, "./good.wasm"));

        writeText(filesystem, "/mnt/ssd/broken.wat",
                "(module (func (export \"run\") (call $missing)))");
        String output = sh(filesystem, "wat2wasm broken.wat broken.wasm");
        assertTrue(output.contains("wat2wasm:"), output);
        assertTrue(output.substring("wat2wasm:".length()).trim().length() > 0,
                "parser error text must be reported: " + output);
        assertFalse(filesystem.exists("/mnt/ssd/broken.wasm"));
    }

    @Test
    void devAndDfListPeripheralDisks() {
        ComputerFilesystem filesystem = computerWithBios();
        String dev = sh(filesystem, "dev");
        assertTrue(dev.contains("devices:"), dev);
        assertTrue(dev.contains("disk:/mnt/ssd"), dev);
        assertTrue(dev.contains("disk:/mnt/bios"), dev);

        String df = sh(filesystem, "df");
        assertTrue(df.contains("capacity=8388608"), df);
        assertTrue(df.contains("used="), df);
    }

    @Test
    void shellUtilities() {
        ComputerFilesystem filesystem = computerWithBios();
        assertNull(filesystem.writeFile("/mnt/ssd/data.bin", new byte[]{0x41, 0x42, 0, 0x43, 0x44}));
        assertTrue(sh(filesystem, "stat data.bin").contains("size=5"), sh(filesystem, "stat data.bin"));
        assertTrue(sh(filesystem, "hexdump data.bin").contains("41 42 00 43 44"));
        assertTrue(sh(filesystem, "uname").contains("WASM-OS"));
        assertTrue(sh(filesystem, "ls").contains("data.bin"));
        String help = sh(filesystem, "help");
        assertTrue(help.contains("hexdump") && help.contains("base64") && help.contains("wat2wasm"), help);
    }

    @Test
    void pathSearchAndAppletDispatch() {
        ComputerFilesystem filesystem = computerWithBios();
        assertNull(filesystem.mkdir("/mnt/ssd/bin", true));
        writeText(filesystem, "/mnt/ssd/bin/ext.wat", printProgram("EXT\n"));

        assertEquals("EXT\n", sh(filesystem, "ext"));
        assertEquals("EXT\n", sh(filesystem, "run ext"));

        // BusyBox-style invocation: argv[0] selects the applet directly.
        String direct = runCore(filesystem, "echo", "direct-applet");
        assertEquals("direct-applet\n", direct);

        assertTrue(sh(filesystem, "definitely-missing-cmd").contains("command not found"));
    }
    @Test
    void base64PaddingCases() {
        ComputerFilesystem filesystem = computerWithBios();
        writeText(filesystem, "/mnt/ssd/two.txt", "hi");
        assertEquals("aGk=", sh(filesystem, "base64 two.txt").trim());
        writeText(filesystem, "/mnt/ssd/one.txt", "h");
        assertEquals("aA==", sh(filesystem, "base64 one.txt").trim());
        writeText(filesystem, "/mnt/ssd/three.txt", "hij");
        assertEquals("aGlq", sh(filesystem, "base64 three.txt").trim());

        byte[] binary = new byte[]{0, 1, 2, 3, (byte) 250, (byte) 251, (byte) 252, (byte) 253};
        assertNull(filesystem.writeFile("/mnt/ssd/raw.bin", binary));
        assertEquals(Base64.getEncoder().encodeToString(binary),
                sh(filesystem, "base64 raw.bin").trim());
    }

    @Test
    void base64RejectsTruncatedTails() {
        ComputerFilesystem filesystem = computerWithBios();
        writeText(filesystem, "/mnt/ssd/bad.b64", "aGk");
        String output = sh(filesystem, "base64 -d bad.b64 out.bin");
        assertTrue(output.contains("invalid base64"), output);
        assertEquals(0, filesystem.size("/mnt/ssd/out.bin"));
    }

    @Test
    void cpSelfCopyPreservesContent() {
        ComputerFilesystem filesystem = computerWithBios();
        writeText(filesystem, "/mnt/ssd/a.txt", "precious\n");
        String output = sh(filesystem, "cp a.txt a.txt");
        assertTrue(output.contains("same file"), output);
        assertEquals("precious\n",
                new String(filesystem.readFile("/mnt/ssd/a.txt"), StandardCharsets.UTF_8));
        sh(filesystem, "cp a.txt ./a.txt");
        assertEquals("precious\n",
                new String(filesystem.readFile("/mnt/ssd/a.txt"), StandardCharsets.UTF_8));
        sh(filesystem, "cp a.txt /mnt/ssd/a.txt");
        assertEquals("precious\n",
                new String(filesystem.readFile("/mnt/ssd/a.txt"), StandardCharsets.UTF_8));
    }

    @Test
    void mkdirParentsReportsErrors() {
        ComputerFilesystem filesystem = computerWithBios();
        String output = sh(filesystem, "mkdir -p /etc/newdir");
        assertTrue(output.contains("mkdir:"), output);
        sh(filesystem, "mkdir -p x/y/z");
        assertTrue(filesystem.isDirectory("/mnt/ssd/x/y/z"));
    }

    @Test
    void lsMultipleArguments() {
        ComputerFilesystem filesystem = computerWithBios();
        assertNull(filesystem.mkdir("/mnt/ssd/da", true));
        assertNull(filesystem.mkdir("/mnt/ssd/db", true));
        writeText(filesystem, "/mnt/ssd/da/one.txt", "1");
        writeText(filesystem, "/mnt/ssd/db/two.txt", "2");
        String output = sh(filesystem, "ls da db");
        assertTrue(output.contains("da:"), output);
        assertTrue(output.contains("one.txt"), output);
        assertTrue(output.contains("db:"), output);
        assertTrue(output.contains("two.txt"), output);
    }

    @Test
    void mvIntoDirectoryAppendsName() {
        ComputerFilesystem filesystem = computerWithBios();
        assertNull(filesystem.mkdir("/mnt/ssd/target", true));
        writeText(filesystem, "/mnt/ssd/move-me.txt", "data");
        sh(filesystem, "mv move-me.txt target");
        assertFalse(filesystem.exists("/mnt/ssd/move-me.txt"));
        assertTrue(filesystem.isFile("/mnt/ssd/target/move-me.txt"));
    }

    @Test
    void rmLargeDirectoryCleansUpCompletely() {
        ComputerFilesystem filesystem = computerWithBios();
        assertNull(filesystem.mkdir("/mnt/ssd/bigdir", true));
        for (int i = 0; i < 250; i++) {
            assertNull(filesystem.writeFile("/mnt/ssd/bigdir/f" + i + ".txt",
                    "x".getBytes(StandardCharsets.UTF_8)));
        }
        sh(filesystem, "rm -r bigdir");
        assertFalse(filesystem.exists("/mnt/ssd/bigdir"),
                "directory with a listing longer than one buffer must still be removed");
    }

    @Test
    void hexdumpReportsTruncation() {
        ComputerFilesystem filesystem = computerWithBios();
        byte[] big = new byte[70_000];
        for (int i = 0; i < big.length; i++) {
            big[i] = (byte) (i % 251);
        }
        assertNull(filesystem.writeFile("/mnt/ssd/big.bin", big));
        String output = sh(filesystem, "hexdump big.bin");
        assertTrue(output.contains("truncated"), "hexdump must say when it stops early");
    }

    @Test
    void redirectOfExternalCommandDoesNotTruncateTarget() {
        ComputerFilesystem filesystem = computerWithBios();
        writeText(filesystem, "/mnt/ssd/prog.wat", printProgram("RUNOUT\n"));
        writeText(filesystem, "/mnt/ssd/out.txt", "KEEP\n");
        String output = sh(filesystem, "run ./prog.wat > out.txt");
        assertTrue(output.contains("redirection"), output);
        assertFalse(output.contains("RUNOUT"), output);
        assertEquals("KEEP\n",
                new String(filesystem.readFile("/mnt/ssd/out.txt"), StandardCharsets.UTF_8));
    }

    @Test
    void longEchoArgumentIsNotTruncated() {
        ComputerFilesystem filesystem = computerWithBios();
        String output = sh(filesystem, "echo " + "x".repeat(300));
        assertEquals("x".repeat(300) + "\n", output);
    }

}
