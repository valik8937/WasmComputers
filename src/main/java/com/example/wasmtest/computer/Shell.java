package com.example.wasmtest.computer;

import com.example.wasmtest.ModLog;
import com.example.wasmtest.ServerLimits;
import com.example.wasmtest.component.ComponentType;
import com.example.wasmtest.i18n.ModLang;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Line based POSIX-like shell of WASM-OS. Filesystem commands are handled immediately on
 * the server thread; commands that need the WASM runtime are returned as an
 * {@link Outcome} so the block entity can execute them asynchronously with a timeout.
 * Pure Java, easy to unit test.
 */
public final class Shell {
    public enum Kind {HANDLED, RUN, POWER_OFF, REBOOT, OPEN_EDITOR}

    public record Outcome(Kind kind, String name, byte[] code, List<String> args, String editPath) {
        public static Outcome handled() {
            return new Outcome(Kind.HANDLED, null, null, List.of(), null);
        }

        public static Outcome run(String name, byte[] code, List<String> args) {
            return new Outcome(Kind.RUN, name, code, List.copyOf(args), null);
        }

        public static Outcome powerOff() {
            return new Outcome(Kind.POWER_OFF, null, null, List.of(), null);
        }

        public static Outcome reboot() {
            return new Outcome(Kind.REBOOT, null, null, List.of(), null);
        }

        public static Outcome edit(String path) {
            return new Outcome(Kind.OPEN_EDITOR, null, null, List.of(), path);
        }
    }

    public record Program(String name, byte[] code) {
    }

    private record ParsedLine(List<String> tokens, String redirectTarget, boolean append, String error) {
    }

    public static final int MAX_EDITOR_BYTES = EditorLimits.MAX_BYTES;

    private static final Set<String> REDIRECT_UNSUPPORTED = Set.of(
            "run", "micro", "edit", "nano", "reboot", "restart", "shutdown", "poweroff", "halt", "clear", "cls");

    private Shell() {
    }

    public static Outcome execute(String rawLine, HardwareInfo hw, ComputerFilesystem fs, TerminalBuffer terminal) {
        String line = rawLine == null ? "" : rawLine.trim();
        if (line.isEmpty()) {
            return Outcome.handled();
        }
        ParsedLine parsed = parseLine(line);
        if (parsed.error() != null) {
            terminal.println(ModLang.tr("shell.wasmtest.sh_error", ModLang.tr(parsed.error())));
            return Outcome.handled();
        }
        if (parsed.redirectTarget() != null) {
            return executeRedirected(parsed, hw, fs, terminal);
        }
        return executeTokens(parsed.tokens(), hw, fs, terminal);
    }

    private static Outcome executeRedirected(ParsedLine parsed, HardwareInfo hw, ComputerFilesystem fs, TerminalBuffer terminal) {
        String target = parsed.redirectTarget();
        if (parsed.tokens().isEmpty()) {
            byte[] empty = new byte[0];
            String error = parsed.append() ? fs.appendFile(target, empty) : fs.writeFile(target, empty);
            if (error != null) {
                terminal.println(ModLang.tr("shell.wasmtest.sh_error_target", target, error));
            }
            return Outcome.handled();
        }
        String command = parsed.tokens().get(0).toLowerCase(Locale.ROOT);
        if (REDIRECT_UNSUPPORTED.contains(command)) {
            terminal.println(ModLang.tr("shell.wasmtest.redirect_unsupported", parsed.tokens().get(0)));
            return Outcome.handled();
        }
        Outcome outcome;
        String captured;
        terminal.beginCapture();
        try {
            outcome = executeTokens(parsed.tokens(), hw, fs, terminal);
        } finally {
            captured = terminal.endCapture();
        }
        if (outcome.kind() != Kind.HANDLED) {
            terminal.write(captured);
            return outcome;
        }
        byte[] bytes = captured.getBytes(StandardCharsets.UTF_8);
        String error = parsed.append() ? fs.appendFile(target, bytes) : fs.writeFile(target, bytes);
        if (error != null) {
            terminal.println(ModLang.tr("shell.wasmtest.sh_error_target", target, error));
        }
        return Outcome.handled();
    }

    private static Outcome executeTokens(List<String> tokens, HardwareInfo hw, ComputerFilesystem fs, TerminalBuffer terminal) {
        if (tokens.isEmpty()) {
            return Outcome.handled();
        }
        String command = tokens.get(0).toLowerCase(Locale.ROOT);
        List<String> args = tokens.subList(1, tokens.size());

        switch (command) {
            case "help" -> {
                printHelp(terminal);
                return Outcome.handled();
            }
            case "pwd" -> {
                terminal.println(fs.cwd());
                return Outcome.handled();
            }
            case "cd" -> {
                String arg = args.isEmpty() ? null : args.get(0);
                String error = fs.changeCwd(arg);
                if (error != null) {
                    terminal.println(ModLang.tr("shell.wasmtest.cd_error", arg == null ? "~" : arg, error));
                }
                return Outcome.handled();
            }
            case "ls" -> {
                listCommand(args, fs, terminal);
                return Outcome.handled();
            }
            case "cat" -> {
                catCommand(args, fs, terminal);
                return Outcome.handled();
            }
            case "mkdir" -> {
                mkdirCommand(args, fs, terminal);
                return Outcome.handled();
            }
            case "rmdir" -> {
                rmdirCommand(args, fs, terminal);
                return Outcome.handled();
            }
            case "rm", "del" -> {
                rmCommand(args, fs, terminal);
                return Outcome.handled();
            }
            case "touch" -> {
                touchCommand(args, fs, terminal);
                return Outcome.handled();
            }
            case "cp", "copy" -> {
                copyCommand(args, fs, terminal);
                return Outcome.handled();
            }
            case "mv", "move", "ren" -> {
                moveCommand(args, fs, terminal);
                return Outcome.handled();
            }
            case "write" -> {
                writeCommand(args, fs, terminal);
                return Outcome.handled();
            }
            case "micro", "edit", "nano" -> {
                return microCommand(args, fs, terminal);
            }
            case "run" -> {
                return runCommand(tokens, fs, terminal);
            }
            case "mount" -> {
                mountCommand(fs, terminal);
                return Outcome.handled();
            }
            case "df" -> {
                dfCommand(fs, terminal);
                return Outcome.handled();
            }
            case "sysinfo", "components" -> {
                printSysInfo(hw, fs, terminal);
                return Outcome.handled();
            }
            case "log", "logs", "dmesg" -> {
                printLog(terminal);
                return Outcome.handled();
            }
            case "uname" -> {
                terminal.println(ModLang.tr("shell.wasmtest.uname"));
                return Outcome.handled();
            }
            case "echo" -> {
                terminal.println(String.join(" ", args));
                return Outcome.handled();
            }
            case "clear", "cls" -> {
                terminal.clear();
                return Outcome.handled();
            }
            case "reboot", "restart" -> {
                return Outcome.reboot();
            }
            case "shutdown", "poweroff", "halt" -> {
                return Outcome.powerOff();
            }
            case "ver", "version" -> {
                terminal.println(ModLang.tr("shell.wasmtest.version"));
                return Outcome.handled();
            }
            default -> {
                Outcome external = externalCommand(tokens, fs, terminal);
                if (external != null) {
                    return external;
                }
                terminal.println(ModLang.tr("shell.wasmtest.unknown_command", tokens.get(0)));
                return Outcome.handled();
            }
        }
    }

    // ------------------------------------------------------------------
    // Filesystem commands
    // ------------------------------------------------------------------

    private static void listCommand(List<String> args, ComputerFilesystem fs, TerminalBuffer terminal) {
        boolean longFormat = false;
        List<String> paths = new ArrayList<>();
        boolean endOfOptions = false;
        for (String arg : args) {
            if (!endOfOptions && arg.equals("--")) {
                endOfOptions = true;
            } else if (!endOfOptions && arg.startsWith("-") && arg.length() > 1) {
                for (int i = 1; i < arg.length(); i++) {
                    char option = arg.charAt(i);
                    if (option == 'l') {
                        longFormat = true;
                    } else if (option == 'a' || option == 'h') {
                        // no hidden files and always human readable sizes; accepted for familiarity
                    } else if (option == '1') {
                        // single column is already the default
                    } else {
                        terminal.println(ModLang.tr("shell.wasmtest.ls.invalid_option", String.valueOf(option)));
                        return;
                    }
                }
            } else {
                paths.add(arg);
            }
        }
        if (paths.isEmpty()) {
            paths.add(".");
        }
        boolean headers = paths.size() > 1;
        for (int index = 0; index < paths.size(); index++) {
            String path = paths.get(index);
            if (headers) {
                if (index > 0) {
                    terminal.println("");
                }
                terminal.println(path + ":");
            }
            if (!fs.exists(path)) {
                terminal.println(ModLang.tr("shell.wasmtest.ls.no_such", path));
                continue;
            }
            if (fs.isFile(path)) {
                printLsEntry(ComputerFilesystem.basename(fs.resolve(path)), false, fs.size(path), longFormat, terminal);
                continue;
            }
            List<VirtualFileSystem.Entry> entries = fs.list(path);
            if (entries == null) {
                terminal.println(ModLang.tr("shell.wasmtest.ls.not_directory", path));
                continue;
            }
            if (longFormat) {
                for (VirtualFileSystem.Entry entry : entries) {
                    printLsEntry(entry.name(), entry.directory(), entry.size(), true, terminal);
                }
            } else {
                StringBuilder line = new StringBuilder();
                for (VirtualFileSystem.Entry entry : entries) {
                    String name = entry.name() + (entry.directory() ? "/" : "");
                    if (line.length() > 0 && line.length() + 2 + name.length() > 100) {
                        terminal.println(line.toString());
                        line.setLength(0);
                    }
                    if (line.length() > 0) {
                        line.append("  ");
                    }
                    line.append(name);
                }
                if (line.length() > 0) {
                    terminal.println(line.toString());
                }
            }
        }
    }

    private static void printLsEntry(String name, boolean directory, int size, boolean longFormat, TerminalBuffer terminal) {
        if (longFormat) {
            terminal.println((directory ? "d" : "-") + " " + String.format(Locale.ROOT, "%8d", size) + " " + name + (directory ? "/" : ""));
        } else {
            terminal.println(name + (directory ? "/" : ""));
        }
    }

    private static void catCommand(List<String> args, ComputerFilesystem fs, TerminalBuffer terminal) {
        if (args.isEmpty()) {
            terminal.println(ModLang.tr("shell.wasmtest.cat.usage"));
            return;
        }
        for (String name : args) {
            if (fs.isDirectory(name)) {
                terminal.println(ModLang.tr("shell.wasmtest.cat.directory", name));
                continue;
            }
            byte[] data = fs.readFileOrRom(name);
            if (data == null) {
                terminal.println(ModLang.tr("shell.wasmtest.cat.no_such", name));
                continue;
            }
            String text = new String(data, StandardCharsets.UTF_8);
            terminal.write(text);
            if (!text.endsWith("\n")) {
                terminal.write("\n");
            }
        }
    }

    private static void mkdirCommand(List<String> args, ComputerFilesystem fs, TerminalBuffer terminal) {
        boolean parents = false;
        List<String> paths = new ArrayList<>();
        boolean endOfOptions = false;
        for (String arg : args) {
            if (!endOfOptions && arg.equals("--")) {
                endOfOptions = true;
            } else if (!endOfOptions && (arg.equals("-p") || arg.equals("--parents"))) {
                parents = true;
            } else if (!endOfOptions && arg.startsWith("-") && arg.length() > 1) {
                terminal.println(ModLang.tr("shell.wasmtest.mkdir.invalid_option", arg.substring(1)));
                return;
            } else {
                paths.add(arg);
            }
        }
        if (paths.isEmpty()) {
            terminal.println(ModLang.tr("shell.wasmtest.mkdir.missing_operand"));
            return;
        }
        for (String path : paths) {
            String error = fs.mkdir(path, parents);
            if (error != null) {
                terminal.println(ModLang.tr("shell.wasmtest.mkdir.error", path, error));
            }
        }
    }

    private static void rmdirCommand(List<String> args, ComputerFilesystem fs, TerminalBuffer terminal) {
        if (args.isEmpty()) {
            terminal.println(ModLang.tr("shell.wasmtest.rmdir.missing_operand"));
            return;
        }
        for (String path : args) {
            if (!fs.exists(path)) {
                terminal.println(ModLang.tr("shell.wasmtest.rmdir.no_such", path));
            } else if (!fs.isDirectory(path)) {
                terminal.println(ModLang.tr("shell.wasmtest.rmdir.not_directory", path));
            } else {
                String error = fs.delete(path, false);
                if (error != null) {
                    terminal.println(ModLang.tr("shell.wasmtest.rmdir.error", path, error));
                }
            }
        }
    }

    private static void rmCommand(List<String> args, ComputerFilesystem fs, TerminalBuffer terminal) {
        boolean recursive = false;
        boolean force = false;
        List<String> paths = new ArrayList<>();
        boolean endOfOptions = false;
        for (String arg : args) {
            if (!endOfOptions && arg.equals("--")) {
                endOfOptions = true;
            } else if (!endOfOptions && (arg.equals("--recursive"))) {
                recursive = true;
            } else if (!endOfOptions && (arg.equals("--force"))) {
                force = true;
            } else if (!endOfOptions && arg.startsWith("-") && arg.length() > 1) {
                for (int i = 1; i < arg.length(); i++) {
                    char option = arg.charAt(i);
                    if (option == 'r' || option == 'R') {
                        recursive = true;
                    } else if (option == 'f') {
                        force = true;
                    } else {
                        terminal.println(ModLang.tr("shell.wasmtest.rm.invalid_option", String.valueOf(option)));
                        return;
                    }
                }
            } else {
                paths.add(arg);
            }
        }
        if (paths.isEmpty()) {
            if (!force) {
                terminal.println(ModLang.tr("shell.wasmtest.rm.missing_operand"));
            }
            return;
        }
        for (String path : paths) {
            if (!fs.exists(path)) {
                if (!force) {
                    terminal.println(ModLang.tr("shell.wasmtest.rm.no_such", path));
                }
                continue;
            }
            if (fs.isDirectory(path) && !recursive) {
                terminal.println(ModLang.tr("shell.wasmtest.rm.is_directory", path));
                continue;
            }
            String error = fs.delete(path, recursive);
            if (error != null) {
                terminal.println(ModLang.tr("shell.wasmtest.rm.error", path, error));
            }
        }
    }

    private static void touchCommand(List<String> args, ComputerFilesystem fs, TerminalBuffer terminal) {
        if (args.isEmpty()) {
            terminal.println(ModLang.tr("shell.wasmtest.touch.missing_operand"));
            return;
        }
        for (String path : args) {
            if (fs.exists(path)) {
                continue;
            }
            String error = fs.writeFile(path, new byte[0]);
            if (error != null) {
                terminal.println(ModLang.tr("shell.wasmtest.touch.error", path, error));
            }
        }
    }

    private static void copyCommand(List<String> args, ComputerFilesystem fs, TerminalBuffer terminal) {
        boolean recursive = false;
        List<String> paths = new ArrayList<>();
        boolean endOfOptions = false;
        for (String arg : args) {
            if (!endOfOptions && arg.equals("--")) {
                endOfOptions = true;
            } else if (!endOfOptions && (arg.equals("-r") || arg.equals("-R") || arg.equals("-a") || arg.equals("--recursive"))) {
                recursive = true;
            } else if (!endOfOptions && arg.startsWith("-") && arg.length() > 1) {
                terminal.println(ModLang.tr("shell.wasmtest.cp.invalid_option", arg.substring(1)));
                return;
            } else {
                paths.add(arg);
            }
        }
        if (paths.size() != 2) {
            terminal.println(ModLang.tr("shell.wasmtest.cp.usage"));
            return;
        }
        String error = fs.copy(paths.get(0), paths.get(1), recursive);
        if (error != null) {
            terminal.println(ModLang.tr("shell.wasmtest.cp.error", error));
        }
    }

    private static void moveCommand(List<String> args, ComputerFilesystem fs, TerminalBuffer terminal) {
        if (args.size() != 2) {
            terminal.println(ModLang.tr("shell.wasmtest.mv.usage"));
            return;
        }
        String error = fs.move(args.get(0), args.get(1));
        if (error != null) {
            terminal.println(ModLang.tr("shell.wasmtest.mv.error", error));
        }
    }

    private static void writeCommand(List<String> args, ComputerFilesystem fs, TerminalBuffer terminal) {
        if (args.size() < 2) {
            terminal.println(ModLang.tr("shell.wasmtest.write.usage"));
            return;
        }
        String file = args.get(0);
        String text = String.join(" ", args.subList(1, args.size())) + "\n";
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        String error = fs.writeFile(file, data);
        if (error != null) {
            terminal.println(ModLang.tr("shell.wasmtest.write.error", file, error));
        } else {
            terminal.println(ModLang.tr("shell.wasmtest.write.success", fs.resolve(file), data.length));
        }
    }

    private static Outcome microCommand(List<String> args, ComputerFilesystem fs, TerminalBuffer terminal) {
        String requested = args.isEmpty() ? "" : args.get(0);
        String fileName = VirtualFileSystem.editorFileName(requested);
        String path = fs.resolve(fileName);
        if (fs.isDirectory(path)) {
            terminal.println(ModLang.tr("shell.wasmtest.micro.directory", requested.isEmpty() ? path : requested));
            return Outcome.handled();
        }
        String parent = dirname(path);
        if (!fs.isDirectory(parent)) {
            terminal.println(ModLang.tr("shell.wasmtest.micro.no_such", requested.isEmpty() ? path : requested));
            return Outcome.handled();
        }
        if (!fs.isWritable(path)) {
            terminal.println(ModLang.tr("shell.wasmtest.micro.read_only", requested.isEmpty() ? path : requested));
            return Outcome.handled();
        }
        if (fs.isFile(path) && fs.size(path) > MAX_EDITOR_BYTES) {
            terminal.println(ModLang.tr("shell.wasmtest.micro.too_large", requested, ModLang.formatBytes(EditorLimits.MAX_BYTES)));
            return Outcome.handled();
        }
        return Outcome.edit(path);
    }

    private static String dirname(String absolutePath) {
        int slash = absolutePath.lastIndexOf('/');
        return slash <= 0 ? "/" : absolutePath.substring(0, slash);
    }

    // ------------------------------------------------------------------
    // Other commands
    // ------------------------------------------------------------------

    /** Directories searched for bare program names, in order (after shell builtins). */
    private static final List<String> PROGRAM_SEARCH_DIRS = List.of(
            "/mnt/ssd/bin", "/mnt/usb/bin", "/mnt/flash/bin");

    /**
     * Executes a non-builtin command token. Path-like heads ({@code ./}, {@code ../} or
     * absolute) resolve against the working directory and run directly; bare names are
     * looked up in {@link #PROGRAM_SEARCH_DIRS} (then the read-only ROM). Returns
     * {@code null} when nothing matches so the caller can report an unknown command.
     */
    private static Outcome externalCommand(List<String> tokens, ComputerFilesystem fs, TerminalBuffer terminal) {
        String head = tokens.get(0);
        Program program;
        if (head.indexOf('/') >= 0 || head.startsWith("~")) {
            program = resolveProgram(head, fs);
            if (program == null) {
                terminal.println(ModLang.tr("shell.wasmtest.run.not_found", head));
                terminal.println(ModLang.tr("shell.wasmtest.run.try_ls"));
                return Outcome.handled();
            }
        } else {
            program = resolveSearchPath(head, fs);
            if (program == null) {
                return null;
            }
        }
        List<String> programArgs = new ArrayList<>();
        programArgs.add(program.name());
        for (int i = 1; i < tokens.size(); i++) {
            programArgs.add(tokens.get(i));
        }
        return Outcome.run(program.name(), program.code(), programArgs);
    }

    /** Searches the bin directories (then ROM) for a bare program name with optional extension. */
    private static Program resolveSearchPath(String requested, ComputerFilesystem fs) {
        if (requested == null || requested.isEmpty()) {
            return null;
        }
        List<String> candidates = programCandidates(requested);
        for (String candidate : candidates) {
            for (String dir : PROGRAM_SEARCH_DIRS) {
                Program program = programInDirectory(fs, dir, candidate);
                if (program != null) {
                    return program;
                }
            }
        }
        for (String candidate : candidates) {
            byte[] rom = Rom.read(candidate);
            if (rom != null) {
                return new Program(candidate, rom);
            }
        }
        return null;
    }

    private static Program programInDirectory(ComputerFilesystem fs, String directory, String candidate) {
        String path = directory + "/" + candidate;
        if (fs.isFile(path)) {
            byte[] data = fs.readFile(path);
            if (data != null) {
                return new Program(fs.resolve(path), data);
            }
        }
        return null;
    }

    private static List<String> programCandidates(String requested) {
        List<String> candidates = new ArrayList<>();
        candidates.add(requested);
        if (!requested.endsWith(".wat") && !requested.endsWith(".wasm")) {
            candidates.add(requested + ".wat");
            candidates.add(requested + ".wasm");
        }
        return candidates;
    }

    private static Outcome runCommand(List<String> tokens, ComputerFilesystem fs, TerminalBuffer terminal) {
        if (tokens.size() < 2) {
            terminal.println(ModLang.tr("shell.wasmtest.run.usage"));
            return Outcome.handled();
        }
        String requested = tokens.get(1);
        Program program = resolveProgram(requested, fs);
        if (program == null) {
            terminal.println(ModLang.tr("shell.wasmtest.run.not_found", requested));
            terminal.println(ModLang.tr("shell.wasmtest.run.try_ls"));
            return Outcome.handled();
        }
        List<String> programArgs = new ArrayList<>();
        programArgs.add(program.name());
        for (int i = 2; i < tokens.size(); i++) {
            programArgs.add(tokens.get(i));
        }
        return Outcome.run(program.name(), program.code(), programArgs);
    }

    private static void mountCommand(ComputerFilesystem fs, TerminalBuffer terminal) {
        for (ComputerFilesystem.MountStatus status : fs.mounts()) {
            terminal.println(ModLang.tr("shell.wasmtest.mount.line", status.name(), status.path(), status.type(),
                    status.usedBytes(), status.capacityBytes()));
        }
    }

    private static void dfCommand(ComputerFilesystem fs, TerminalBuffer terminal) {
        terminal.println(ModLang.tr("shell.wasmtest.df.header"));
        for (ComputerFilesystem.MountStatus status : fs.mounts()) {
            terminal.println(ModLang.tr("shell.wasmtest.df.row",
                    status.name(), status.capacityBytes(), status.usedBytes(), status.path()));
        }
        terminal.println(ModLang.tr("shell.wasmtest.df.total",
                fs.usedBytes(), fs.capacityBytes(), fs.drives().size()));
    }

    private static void printHelp(TerminalBuffer terminal) {
        terminal.write(ModLang.tr("shell.wasmtest.help", String.join(" ", Rom.list())));
        terminal.ensureNewline();
    }

    private static void printSysInfo(HardwareInfo hw, ComputerFilesystem fs, TerminalBuffer terminal) {
        terminal.println(ModLang.tr("shell.wasmtest.sysinfo.header"));
        terminal.println(ModLang.tr("shell.wasmtest.sysinfo.cpu", hw.cpu(), hw.ram(), hw.gpu()));
        terminal.println(ModLang.tr("shell.wasmtest.sysinfo.ram", hw.ramPages(),
                ModLang.formatBytes((long) hw.ramPages() * HardwareInfo.WASM_PAGE_BYTES),
                ModLang.formatBytes(ServerLimits.maxRamBytes())));
        terminal.println(ModLang.tr("shell.wasmtest.sysinfo.bios_flash", hw.biosFlash(),
                ModLang.formatBytes(MountedDrive.capacityFor(ComponentType.BIOS_FLASH_DRIVE)), hw.flash(),
                ModLang.formatBytes(MountedDrive.capacityFor(ComponentType.FLASH_DRIVE))));
        terminal.println(ModLang.tr("shell.wasmtest.sysinfo.ssd_hdd", hw.ssd(),
                ModLang.formatBytes(MountedDrive.capacityFor(ComponentType.SSD)), hw.hdd(),
                ModLang.formatBytes(MountedDrive.capacityFor(ComponentType.HDD))));
        terminal.println(ModLang.tr("shell.wasmtest.sysinfo.storage",
                fs.usedBytes(), fs.capacityBytes(), fs.drives().size()));
        terminal.println(ModLang.tr("shell.wasmtest.sysinfo.cwd", fs.cwd()));
        terminal.println(ModLang.tr("shell.wasmtest.sysinfo.host_api"));
    }

    private static void printLog(TerminalBuffer terminal) {
        List<String> entries = ModLog.recent();
        if (entries.isEmpty()) {
            terminal.println(ModLang.tr("shell.wasmtest.log.empty"));
            return;
        }
        for (String entry : entries) {
            terminal.println(entry);
        }
    }

    // ------------------------------------------------------------------
    // Program resolution
    // ------------------------------------------------------------------

    /**
     * Resolves a program name (with or without .wat/.wasm extension). Path-like names
     * (containing {@code /}) resolve against the working directory directly; bare names
     * are searched in the working directory, then {@link #PROGRAM_SEARCH_DIRS}, then ROM.
     */
    public static Program resolveProgram(String requested, ComputerFilesystem fs) {
        if (requested == null || requested.isEmpty()) {
            return null;
        }
        List<String> candidates = programCandidates(requested);
        boolean pathLike = requested.indexOf('/') >= 0 || requested.startsWith("~");
        for (String candidate : candidates) {
            if (pathLike) {
                if (fs.isFile(candidate)) {
                    byte[] data = fs.readFile(candidate);
                    if (data != null) {
                        return new Program(fs.resolve(candidate), data);
                    }
                }
            } else {
                if (fs.isFile(candidate)) {
                    byte[] data = fs.readFile(candidate);
                    if (data != null) {
                        return new Program(candidate, data);
                    }
                }
                for (String dir : PROGRAM_SEARCH_DIRS) {
                    Program program = programInDirectory(fs, dir, candidate);
                    if (program != null) {
                        return program;
                    }
                }
                byte[] rom = Rom.read(candidate);
                if (rom != null) {
                    return new Program(candidate, rom);
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Command line parsing
    // ------------------------------------------------------------------

    private static ParsedLine parseLine(String line) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inToken = false;
        char quote = 0;
        boolean awaitingTarget = false;
        String redirectTarget = null;
        boolean append = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                    inToken = true;
                } else if (c == '\\' && quote == '"' && i + 1 < line.length()) {
                    current.append(line.charAt(++i));
                    inToken = true;
                } else {
                    current.append(c);
                    inToken = true;
                }
                continue;
            }
            if (c == '\'' || c == '"') {
                quote = c;
                inToken = true;
                continue;
            }
            if (c == '\\' && i + 1 < line.length()) {
                current.append(line.charAt(++i));
                inToken = true;
                continue;
            }
            if (Character.isWhitespace(c)) {
                if (inToken) {
                    String token = current.toString();
                    if (awaitingTarget) {
                        redirectTarget = token;
                        awaitingTarget = false;
                    } else {
                        tokens.add(token);
                    }
                    current.setLength(0);
                    inToken = false;
                }
                continue;
            }
            if (c == '>') {
                if (inToken) {
                    if (awaitingTarget) {
                        return new ParsedLine(List.of(), null, false, "shell.wasmtest.syntax.redirect");
                    }
                    tokens.add(current.toString());
                    current.setLength(0);
                    inToken = false;
                }
                if (awaitingTarget || redirectTarget != null) {
                    return new ParsedLine(List.of(), null, false, "shell.wasmtest.syntax.redirect");
                }
                if (i + 1 < line.length() && line.charAt(i + 1) == '>') {
                    append = true;
                    i++;
                }
                awaitingTarget = true;
                continue;
            }
            current.append(c);
            inToken = true;
        }
        if (quote != 0) {
            return new ParsedLine(List.of(), null, false, "shell.wasmtest.syntax.quote");
        }
        if (inToken) {
            String token = current.toString();
            if (awaitingTarget) {
                redirectTarget = token;
                awaitingTarget = false;
            } else {
                tokens.add(token);
            }
        }
        if (awaitingTarget) {
            return new ParsedLine(List.of(), null, false, "shell.wasmtest.syntax.missing_target");
        }
        if (redirectTarget != null && redirectTarget.isEmpty()) {
            return new ParsedLine(List.of(), null, false, "shell.wasmtest.syntax.empty_target");
        }
        return new ParsedLine(List.copyOf(tokens), redirectTarget, append, null);
    }
}
