package com.example.wasmtest;

import com.example.wasmtest.computer.ComputerFilesystem;
import com.example.wasmtest.computer.HardwareInfo;
import com.example.wasmtest.computer.Shell;
import com.example.wasmtest.computer.TerminalBuffer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModLogTest {
    @Test
    void recentLogIsBoundedAndReadableFromShell() {
        // The pure-Java test classpath has no SLF4J, so ModLog falls back to JUL.
        Logger.getLogger("WasmComputers").setLevel(Level.OFF);
        ModLog.clear();
        for (int i = 0; i < ModLog.MAX_ENTRIES + 5; i++) {
            ModLog.warn("entry-" + i);
        }

        List<String> recent = ModLog.recent();
        assertEquals(ModLog.MAX_ENTRIES, recent.size());
        assertTrue(recent.get(0).contains("entry-5"));
        assertTrue(recent.get(recent.size() - 1).contains("entry-" + (ModLog.MAX_ENTRIES + 4)));

        TerminalBuffer terminal = new TerminalBuffer();
        Shell.Outcome outcome = Shell.execute("logs", HardwareInfo.EMPTY, new ComputerFilesystem(), terminal);
        assertEquals(Shell.Kind.HANDLED, outcome.kind());
        assertTrue(terminal.lines().stream()
                .anyMatch(line -> line.contains("entry-" + (ModLog.MAX_ENTRIES + 4))));
    }

    @Test
    void emptyLogIsReportedByShell() {
        Logger.getLogger("WasmComputers").setLevel(Level.OFF);
        ModLog.clear();
        TerminalBuffer terminal = new TerminalBuffer();
        Shell.Outcome outcome = Shell.execute("log", HardwareInfo.EMPTY, new ComputerFilesystem(), terminal);
        assertEquals(Shell.Kind.HANDLED, outcome.kind());
        assertEquals(1, terminal.lines().size());
        assertTrue(!terminal.lines().get(0).isBlank());
    }
}
