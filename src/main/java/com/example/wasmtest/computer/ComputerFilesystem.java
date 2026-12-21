package com.example.wasmtest.computer;

import com.example.wasmtest.component.ComponentType;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The full filesystem visible inside WASM-OS. It provides a Linux-like read-only system
 * tree ({@code /bin}, {@code /etc}, {@code /home}, {@code /usr}), a small writable
 * {@code /tmp} tmpfs, and automatically mounts every installed storage component under
 * {@code /mnt/<name>} (for example {@code /mnt/ssd}, {@code /mnt/hdd}, {@code /mnt/bios},
 * {@code /mnt/flash}). Pure Java and thread safe so background WebAssembly programs can
 * use it while the server thread inspects the same mounts.
 */
public final class ComputerFilesystem {
    public static final int TMPFS_CAPACITY = 2 * 1024 * 1024;
    public static final String MOUNT_ROOT = "/mnt";
    public static final String TMP_PATH = "/tmp";
    public static final String HOME_PATH = "/home";
    public static final List<String> ROOT_DIRECTORIES = List.of("bin", "etc", "home", "mnt", "tmp", "usr");
    private static final List<String> ETC_FILES = List.of("fstab", "hostname", "motd", "os-release");
    private static final int MAX_COPY_DEPTH = 32;
    private static final int MAX_HOST_FILES = 4096;

    public record MountStatus(String name, String path, String type, int slot, int usedBytes, int capacityBytes) {
    }

    /**
     * Firmware found on a mounted BIOS flash drive: prefer the BusyBox-style
     * {@code core.wasm}; fall back to a legacy {@code boot.wat} for old drives.
     */
    public record BiosBoot(byte[] code, String fileName, boolean coreWasm) {
    }

    /** Finds bootable firmware on any mounted BIOS flash, or {@code null} when none exists. */
    public synchronized BiosBoot findBiosBoot() {
        for (MountedDrive drive : drives) {
            if (drive.type() != ComponentType.BIOS_FLASH_DRIVE) {
                continue;
            }
            byte[] core = drive.filesystem().readFile("/core.wasm");
            if (core != null && core.length > 0) {
                return new BiosBoot(core, "core.wasm", true);
            }
            byte[] wat = drive.filesystem().readFile("/boot.wat");
            if (wat != null && wat.length > 0) {
                return new BiosBoot(wat, "boot.wat", false);
            }
        }
        return null;
    }

    private List<MountedDrive> drives = List.of();
    private Map<String, MountedDrive> drivesByName = Map.of();
    private final VirtualFileSystem tmpfs = new VirtualFileSystem(TMPFS_CAPACITY);
    private String cwd = "/";
    private String previousCwd = "/";

    // ------------------------------------------------------------------
    // Drives, mounts and working directory
    // ------------------------------------------------------------------

    /**
     * Replaces the physical drives and assigns deterministic automatic mount names
     * ({@code ssd}, {@code ssd2}, {@code hdd}, {@code flash}, {@code bios}, ...).
     */
    public synchronized void setDrives(Collection<MountedDrive> newDrives) {
        List<MountedDrive> sorted = new ArrayList<>(newDrives);
        sorted.sort(Comparator.comparingInt(MountedDrive::slot));
        Map<String, Integer> counts = new HashMap<>();
        Map<String, MountedDrive> byName = new LinkedHashMap<>();
        List<MountedDrive> mounted = new ArrayList<>();
        for (MountedDrive drive : sorted) {
            String base = MountedDrive.baseName(drive.type());
            if (base == null) {
                continue;
            }
            int count = counts.merge(base, 1, Integer::sum);
            String name = count == 1 ? base : base + count;
            drive.setMountName(name);
            byName.put(name, drive);
            mounted.add(drive);
        }
        this.drives = List.copyOf(mounted);
        this.drivesByName = Map.copyOf(byName);
        if (!isDirectoryLocked(cwd)) {
            cwd = homePathLocked();
            previousCwd = cwd;
        } else if (!isDirectoryLocked(previousCwd)) {
            previousCwd = cwd;
        }
    }

    public synchronized List<MountedDrive> drives() {
        return drives;
    }

    /** Preferred working directory after boot: SSD, then HDD, USB flash, BIOS flash, or /. */
    public synchronized String homePath() {
        return homePathLocked();
    }

    private String homePathLocked() {
        MountedDrive best = null;
        int bestRank = Integer.MAX_VALUE;
        for (MountedDrive drive : drives) {
            int rank = switch (drive.type()) {
                case SSD -> 0;
                case HDD -> 1;
                case FLASH_DRIVE -> 2;
                case BIOS_FLASH_DRIVE -> 3;
                default -> Integer.MAX_VALUE;
            };
            if (rank < bestRank) {
                bestRank = rank;
                best = drive;
            }
        }
        return best == null ? "/" : best.mountPath();
    }

    public synchronized String cwd() {
        return cwd;
    }

    public synchronized String previousCwd() {
        return previousCwd;
    }

    /**
     * Implements {@code cd}. An empty argument goes to the home mount, {@code -} goes to
     * the previous directory.
     *
     * @return {@code null} on success, otherwise a human readable error.
     */
    public synchronized String changeCwd(String input) {
        FsError error = changeCwdResult(input);
        return error == null ? null : error.message();
    }

    /** Typed variant of {@link #changeCwd(String)}. */
    public synchronized FsError changeCwdResult(String input) {
        String target;
        if (input == null || input.isBlank()) {
            target = homePathLocked();
        } else if (input.equals("-")) {
            target = previousCwd;
        } else {
            target = resolveLocked(input);
        }
        if (!existsLocked(target)) {
            return FsError.of(HostAbi.ENOENT, "No such file or directory");
        }
        if (!isDirectoryLocked(target)) {
            return FsError.of(HostAbi.ENOTDIR, "Not a directory");
        }
        if (!target.equals(cwd)) {
            previousCwd = cwd;
            cwd = target;
        }
        return null;
    }

    /** Restores an absolute working directory (for example from NBT); falls back to home. */
    public synchronized void setCwd(String absolutePath) {
        String target = normalizeAbsolute(absolutePath);
        if (existsLocked(target) && isDirectoryLocked(target)) {
            if (!target.equals(cwd)) {
                previousCwd = cwd;
            }
            cwd = target;
        } else {
            cwd = homePathLocked();
            previousCwd = cwd;
        }
    }

    /** Resolves a user supplied path (relative, {@code ~}, absolute) to a normalised absolute path. */
    public synchronized String resolve(String input) {
        return resolveLocked(input);
    }

    private String resolveLocked(String input) {
        String path = input == null ? "" : input.trim();
        if (path.isEmpty()) {
            return cwd;
        }
        if (path.equals("~")) {
            path = homePathLocked();
        } else if (path.startsWith("~/")) {
            path = homePathLocked() + path.substring(1);
        }
        if (!path.startsWith("/")) {
            path = (cwd.equals("/") ? "/" : cwd + "/") + path;
        }
        return normalizeAbsolute(path);
    }

    public static String normalizeAbsolute(String path) {
        if (path == null || path.isEmpty()) {
            return "/";
        }
        Deque<String> parts = new ArrayDeque<>();
        for (String segment : path.split("/")) {
            if (segment.isEmpty() || segment.equals(".")) {
                continue;
            }
            if (segment.equals("..")) {
                if (!parts.isEmpty()) {
                    parts.removeLast();
                }
            } else {
                parts.addLast(segment);
            }
        }
        if (parts.isEmpty()) {
            return "/";
        }
        StringBuilder builder = new StringBuilder();
        for (String part : parts) {
            builder.append('/').append(part);
        }
        return builder.toString();
    }

    public static String joinAbsolute(String directory, String name) {
        if (directory.equals("/")) {
            return "/" + name;
        }
        return directory + "/" + name;
    }

    public static String basename(String absolutePath) {
        if (absolutePath == null || absolutePath.isEmpty() || absolutePath.equals("/")) {
            return absolutePath == null ? "" : "/";
        }
        int slash = absolutePath.lastIndexOf('/');
        return slash >= 0 ? absolutePath.substring(slash + 1) : absolutePath;
    }

    private MountedDrive driveFor(String absolutePath) {
        if (!absolutePath.startsWith("/mnt/")) {
            return null;
        }
        String rest = absolutePath.substring(5);
        int slash = rest.indexOf('/');
        String name = slash < 0 ? rest : rest.substring(0, slash);
        return drivesByName.get(name);
    }

    private static String driveRelative(String absolutePath, MountedDrive drive) {
        String prefix = drive.mountPath();
        if (absolutePath.equals(prefix)) {
            return "/";
        }
        return absolutePath.substring(prefix.length());
    }

    private static boolean isTmpPath(String absolutePath) {
        return absolutePath.equals(TMP_PATH) || absolutePath.startsWith(TMP_PATH + "/");
    }

    /**
     * Whether a file or directory at the given path can be created or modified (it is on a
     * mounted drive or in the writable {@code /tmp} tmpfs).
     */
    public synchronized boolean isWritable(String input) {
        String absolutePath = resolveLocked(input);
        if (absolutePath.equals("/") || isSystemDir(absolutePath) || isSystemFile(absolutePath)) {
            return false;
        }
        if (isTmpPath(absolutePath)) {
            return true;
        }
        return driveFor(absolutePath) != null;
    }

    private static String tmpRelative(String absolutePath) {
        return absolutePath.equals(TMP_PATH) ? "/" : absolutePath.substring(TMP_PATH.length());
    }

    // ------------------------------------------------------------------
    // Synthetic read-only system tree
    // ------------------------------------------------------------------

    private static boolean isSystemDir(String absolutePath) {
        return absolutePath.equals("/")
                || absolutePath.equals("/bin")
                || absolutePath.equals("/etc")
                || absolutePath.equals(HOME_PATH)
                || absolutePath.equals(MOUNT_ROOT)
                || absolutePath.equals("/usr")
                || absolutePath.equals("/usr/bin");
    }

    private static String romNameAt(String absolutePath) {
        String rest;
        if (absolutePath.startsWith("/bin/")) {
            rest = absolutePath.substring(5);
        } else if (absolutePath.startsWith("/usr/bin/")) {
            rest = absolutePath.substring(9);
        } else {
            return null;
        }
        if (rest.isEmpty() || rest.indexOf('/') >= 0) {
            return null;
        }
        return Rom.list().contains(rest) ? rest : null;
    }

    private static boolean isSystemFile(String absolutePath) {
        if (romNameAt(absolutePath) != null) {
            return true;
        }
        return absolutePath.startsWith("/etc/") && ETC_FILES.contains(absolutePath.substring(5));
    }

    private byte[] systemFileContentLocked(String absolutePath) {
        String rom = romNameAt(absolutePath);
        if (rom != null) {
            return Rom.read(rom);
        }
        return switch (absolutePath) {
            case "/etc/os-release" -> utf8("""
                    NAME="WASM-OS"
                    ID=wasmos
                    VERSION="0.2"
                    PRETTY_NAME="WASM-OS 0.2 (Chicory WebAssembly)"
                    """);
            case "/etc/hostname" -> utf8("wasm-os\n");
            case "/etc/motd" -> utf8("""
                    Welcome to WASM-OS!
                    Installed drives are mounted automatically under /mnt.
                    Type 'help' for a list of shell commands.
                    """);
            case "/etc/fstab" -> utf8(fstabTextLocked());
            default -> null;
        };
    }

    private String fstabTextLocked() {
        StringBuilder builder = new StringBuilder("# <mount point> <type> <options>\n");
        for (MountedDrive drive : drives) {
            builder.append(drive.mountPath()).append(' ').append(drive.type().id()).append(" rw 0 0\n");
        }
        builder.append(TMP_PATH).append(" tmpfs rw 0 0\n");
        return builder.toString();
    }

    private static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------
    // Queries
    // ------------------------------------------------------------------

    public synchronized boolean exists(String input) {
        return existsLocked(resolveLocked(input));
    }

    private boolean existsLocked(String absolutePath) {
        if (isSystemDir(absolutePath) || isSystemFile(absolutePath)) {
            return true;
        }
        if (isTmpPath(absolutePath)) {
            return tmpfs.exists(tmpRelative(absolutePath));
        }
        MountedDrive drive = driveFor(absolutePath);
        return drive != null && drive.filesystem().exists(driveRelative(absolutePath, drive));
    }

    public synchronized boolean isDirectory(String input) {
        return isDirectoryLocked(resolveLocked(input));
    }

    private boolean isDirectoryLocked(String absolutePath) {
        if (isSystemDir(absolutePath)) {
            return true;
        }
        if (isSystemFile(absolutePath)) {
            return false;
        }
        if (isTmpPath(absolutePath)) {
            return tmpfs.isDirectory(tmpRelative(absolutePath));
        }
        MountedDrive drive = driveFor(absolutePath);
        return drive != null && drive.filesystem().isDirectory(driveRelative(absolutePath, drive));
    }

    public synchronized boolean isFile(String input) {
        return isFileLocked(resolveLocked(input));
    }

    private boolean isFileLocked(String absolutePath) {
        if (isSystemFile(absolutePath)) {
            return true;
        }
        if (isTmpPath(absolutePath)) {
            return tmpfs.isFile(tmpRelative(absolutePath));
        }
        MountedDrive drive = driveFor(absolutePath);
        return drive != null && drive.filesystem().isFile(driveRelative(absolutePath, drive));
    }

    public synchronized int size(String input) {
        return sizeAbsLocked(resolveLocked(input));
    }

    private int sizeAbsLocked(String absolutePath) {
        if (isSystemFile(absolutePath)) {
            byte[] content = systemFileContentLocked(absolutePath);
            return content == null ? 0 : content.length;
        }
        if (isTmpPath(absolutePath)) {
            return tmpfs.size(tmpRelative(absolutePath));
        }
        MountedDrive drive = driveFor(absolutePath);
        return drive == null ? 0 : drive.filesystem().size(driveRelative(absolutePath, drive));
    }

    /** Reads a file at a path relative to the current directory. Returns {@code null} if not a file. */
    public synchronized byte[] readFile(String input) {
        return readAbsLocked(resolveLocked(input));
    }

    /**
     * Reads a file from the filesystem; when a bare file name is not found, falls back to
     * the built-in ROM (so {@code env.fs_read("boot.wat")} and {@code cat boot.wat} keep
     * working from any directory).
     */
    public synchronized byte[] readFileOrRom(String input) {
        byte[] data = readFile(input);
        if (data != null) {
            return data;
        }
        String trimmed = input == null ? "" : input.trim();
        if (!trimmed.isEmpty() && trimmed.indexOf('/') < 0) {
            return Rom.read(trimmed);
        }
        return null;
    }

    private byte[] readAbsLocked(String absolutePath) {
        if (isSystemFile(absolutePath)) {
            return systemFileContentLocked(absolutePath);
        }
        if (isTmpPath(absolutePath)) {
            return tmpfs.readFile(tmpRelative(absolutePath));
        }
        MountedDrive drive = driveFor(absolutePath);
        if (drive == null) {
            return null;
        }
        return drive.filesystem().readFile(driveRelative(absolutePath, drive));
    }

    /** Result of a range read: requested slice plus an optional typed error. */
    public record RangeRead(byte[] data, FsError error) {
        public boolean ok() {
            return error == null;
        }
    }

    /**
     * Reads at most {@code length} bytes at {@code offset} through the mounted filesystem
     * without loading the whole file.
     */
    public synchronized RangeRead readRange(String input, long offset, int length) {
        if (offset < 0 || length < 0) {
            return new RangeRead(new byte[0], FsError.of(HostAbi.EINVAL, "Invalid range"));
        }
        String absolute = resolveLocked(input);
        if (isSystemFile(absolute)) {
            byte[] content = systemFileContentLocked(absolute);
            if (content == null) {
                return new RangeRead(new byte[0], FsError.of(HostAbi.EIO, "Cannot read system file"));
            }
            if (offset >= content.length || length == 0) {
                return new RangeRead(new byte[0], null);
            }
            int start = (int) offset;
            int count = Math.min(length, content.length - start);
            return new RangeRead(Arrays.copyOfRange(content, start, start + count), null);
        }
        if (isSystemDir(absolute)) {
            return new RangeRead(new byte[0], FsError.of(HostAbi.EISDIR, "Is a directory"));
        }
        if (isTmpPath(absolute)) {
            VirtualFileSystem.RangeRead result = tmpfs.readRange(tmpRelative(absolute), offset, length);
            return new RangeRead(result.data(), result.error());
        }
        MountedDrive drive = driveFor(absolute);
        if (drive == null) {
            return new RangeRead(new byte[0], FsError.of(HostAbi.ENOENT, "No such file or directory"));
        }
        VirtualFileSystem.RangeRead result =
                drive.filesystem().readRange(driveRelative(absolute, drive), offset, length);
        return new RangeRead(result.data(), result.error());
    }

    /** Result of a range read into a caller-supplied buffer. */
    public record RangeReadInto(int length, FsError error) {
        public boolean ok() {
            return error == null;
        }
    }

    /**
     * Reads at most {@code length} bytes at {@code offset} into {@code dst[dstOffset..]}
     * without allocating a temporary file-sized array.
     */
    public synchronized RangeReadInto readRangeInto(String input, long offset, byte[] dst,
                                                     int dstOffset, int length) {
        if (offset < 0 || length < 0 || dst == null || dstOffset < 0
                || dstOffset + length > dst.length) {
            return new RangeReadInto(0, FsError.of(HostAbi.EINVAL, "Invalid range"));
        }
        if (length == 0) {
            return new RangeReadInto(0, null);
        }
        String absolute = resolveLocked(input);
        if (isSystemFile(absolute)) {
            byte[] content = systemFileContentLocked(absolute);
            if (content == null) {
                return new RangeReadInto(0, FsError.of(HostAbi.EIO, "Cannot read system file"));
            }
            if (offset >= content.length) {
                return new RangeReadInto(0, null);
            }
            int start = (int) offset;
            int count = Math.min(length, content.length - start);
            System.arraycopy(content, start, dst, dstOffset, count);
            return new RangeReadInto(count, null);
        }
        if (isSystemDir(absolute)) {
            return new RangeReadInto(0, FsError.of(HostAbi.EISDIR, "Is a directory"));
        }
        if (isTmpPath(absolute)) {
            VirtualFileSystem.RangeReadInto result =
                    tmpfs.readRangeInto(tmpRelative(absolute), offset, dst, dstOffset, length);
            return new RangeReadInto(result.length(), result.error());
        }
        MountedDrive drive = driveFor(absolute);
        if (drive == null) {
            return new RangeReadInto(0, FsError.of(HostAbi.ENOENT, "No such file or directory"));
        }
        VirtualFileSystem.RangeReadInto result = drive.filesystem()
                .readRangeInto(driveRelative(absolute, drive), offset, dst, dstOffset, length);
        return new RangeReadInto(result.length(), result.error());
    }

    /**
     * Writes {@code data} at {@code offset} through the mounted filesystem without reading the
     * whole file. The target file must already exist.
     */
    public synchronized FsError writeRange(String input, long offset, byte[] data) {
        if (offset < 0) {
            return FsError.of(HostAbi.EINVAL, "Invalid range");
        }
        String absolute = resolveLocked(input);
        if (absolute.equals("/") || isSystemDir(absolute) || isSystemFile(absolute)) {
            return FsError.of(HostAbi.EROFS, "Read-only file system");
        }
        if (isTmpPath(absolute)) {
            return tmpfs.writeRange(tmpRelative(absolute), offset, data);
        }
        MountedDrive drive = driveFor(absolute);
        if (drive != null) {
            return drive.filesystem().writeRange(driveRelative(absolute, drive), offset, data);
        }
        if (absolute.startsWith(MOUNT_ROOT + "/")) {
            return FsError.of(HostAbi.ENOENT, "No such file or directory");
        }
        return FsError.of(HostAbi.EROFS, "Read-only file system");
    }

    /** Lists a directory. Returns {@code null} when the path is missing or not a directory. */
    public synchronized List<VirtualFileSystem.Entry> list(String input) {
        return listAbsLocked(resolveLocked(input));
    }

    private List<VirtualFileSystem.Entry> listAbsLocked(String absolutePath) {
        if (absolutePath.equals("/")) {
            List<VirtualFileSystem.Entry> entries = new ArrayList<>();
            for (String name : ROOT_DIRECTORIES) {
                entries.add(new VirtualFileSystem.Entry(name, true, 0));
            }
            return entries;
        }
        if (absolutePath.equals("/bin") || absolutePath.equals("/usr/bin")) {
            List<VirtualFileSystem.Entry> entries = new ArrayList<>();
            for (String name : Rom.list()) {
                byte[] data = Rom.read(name);
                entries.add(new VirtualFileSystem.Entry(name, false, data == null ? 0 : data.length));
            }
            return entries;
        }
        if (absolutePath.equals("/etc")) {
            List<VirtualFileSystem.Entry> entries = new ArrayList<>();
            for (String name : ETC_FILES) {
                byte[] data = systemFileContentLocked("/etc/" + name);
                entries.add(new VirtualFileSystem.Entry(name, false, data == null ? 0 : data.length));
            }
            return entries;
        }
        if (absolutePath.equals(HOME_PATH)) {
            return List.of();
        }
        if (absolutePath.equals(MOUNT_ROOT)) {
            List<String> names = new ArrayList<>(drivesByName.keySet());
            Collections.sort(names);
            List<VirtualFileSystem.Entry> entries = new ArrayList<>(names.size());
            for (String name : names) {
                entries.add(new VirtualFileSystem.Entry(name, true, 0));
            }
            return entries;
        }
        if (absolutePath.equals("/usr")) {
            return List.of(new VirtualFileSystem.Entry("bin", true, 0));
        }
        if (isTmpPath(absolutePath)) {
            return tmpfs.list(tmpRelative(absolutePath));
        }
        MountedDrive drive = driveFor(absolutePath);
        if (drive == null) {
            return null;
        }
        return drive.filesystem().list(driveRelative(absolutePath, drive));
    }

    // ------------------------------------------------------------------
    // Mutations
    // ------------------------------------------------------------------

    /** Creates or overwrites a file. Returns {@code null} on success or an error message. */
    public synchronized String writeFile(String input, byte[] data) {
        FsError error = writeFileResult(input, data);
        return error == null ? null : error.message();
    }

    /** Typed variant of {@link #writeFile(String, byte[])}. */
    public synchronized FsError writeFileResult(String input, byte[] data) {
        return writeAbsResultLocked(resolveLocked(input), data);
    }

    private FsError writeAbsResultLocked(String absolutePath, byte[] data) {
        if (absolutePath.equals("/") || isSystemDir(absolutePath) || isSystemFile(absolutePath)) {
            return FsError.of(HostAbi.EROFS, "Read-only file system");
        }
        if (isTmpPath(absolutePath)) {
            return tmpfs.writeFileResult(tmpRelative(absolutePath), data);
        }
        MountedDrive drive = driveFor(absolutePath);
        if (drive != null) {
            return drive.filesystem().writeFileResult(driveRelative(absolutePath, drive), data);
        }
        if (absolutePath.startsWith(MOUNT_ROOT + "/")) {
            return FsError.of(HostAbi.ENOENT, "No such file or directory");
        }
        return FsError.of(HostAbi.EROFS, "Read-only file system");
    }

    /** Appends bytes to a file, creating it when missing. */
    public synchronized String appendFile(String input, byte[] data) {
        String absolutePath = resolveLocked(input);
        if (existsLocked(absolutePath)) {
            if (isDirectoryLocked(absolutePath)) {
                return "Is a directory";
            }
            if (isSystemFile(absolutePath)) {
                return "Read-only file system";
            }
            byte[] existing = readAbsLocked(absolutePath);
            byte[] extra = data == null ? new byte[0] : data;
            if (existing == null) {
                existing = new byte[0];
            }
            byte[] combined = new byte[existing.length + extra.length];
            System.arraycopy(existing, 0, combined, 0, existing.length);
            System.arraycopy(extra, 0, combined, existing.length, extra.length);
            FsError error = writeAbsResultLocked(absolutePath, combined);
            return error == null ? null : error.message();
        }
        FsError error = writeAbsResultLocked(absolutePath, data);
        return error == null ? null : error.message();
    }

    public synchronized String mkdir(String input, boolean parents) {
        FsError error = mkdirResult(input, parents);
        return error == null ? null : error.message();
    }

    /** Typed variant of {@link #mkdir(String, boolean)}. */
    public synchronized FsError mkdirResult(String input, boolean parents) {
        return mkdirAbsResultLocked(resolveLocked(input), parents);
    }

    private FsError mkdirAbsResultLocked(String absolutePath, boolean parents) {
        if (existsLocked(absolutePath)) {
            if (isDirectoryLocked(absolutePath)) {
                return parents ? null : FsError.of(HostAbi.EEXIST, "File exists");
            }
            return FsError.of(HostAbi.EEXIST, "File exists");
        }
        if (isTmpPath(absolutePath)) {
            return tmpfs.mkdirResult(tmpRelative(absolutePath), parents);
        }
        MountedDrive drive = driveFor(absolutePath);
        if (drive != null) {
            return drive.filesystem().mkdirResult(driveRelative(absolutePath, drive), parents);
        }
        if (absolutePath.startsWith(MOUNT_ROOT + "/")) {
            return FsError.of(HostAbi.ENOENT, "No such file or directory");
        }
        return FsError.of(HostAbi.EROFS, "Read-only file system");
    }

    public synchronized String delete(String input, boolean recursive) {
        FsError error = deleteResult(input, recursive);
        return error == null ? null : error.message();
    }

    /** Typed variant of {@link #delete(String, boolean)}. */
    public synchronized FsError deleteResult(String input, boolean recursive) {
        return deleteAbsResultLocked(resolveLocked(input), recursive);
    }

    private FsError deleteProtectionResult(String absolutePath) {
        if (absolutePath.equals("/") || isSystemDir(absolutePath) || isSystemFile(absolutePath)) {
            return FsError.of(HostAbi.EROFS, "Read-only file system");
        }
        if (absolutePath.equals(TMP_PATH)) {
            return FsError.of(HostAbi.EBUSY, "Device or resource busy");
        }
        MountedDrive drive = driveFor(absolutePath);
        if (drive != null && driveRelative(absolutePath, drive).equals("/")) {
            return FsError.of(HostAbi.EBUSY, "Device or resource busy");
        }
        if (drive != null || isTmpPath(absolutePath)) {
            return null;
        }
        return FsError.of(HostAbi.EROFS, "Read-only file system");
    }

    private FsError deleteAbsResultLocked(String absolutePath, boolean recursive) {
        if (!existsLocked(absolutePath)) {
            return FsError.of(HostAbi.ENOENT, "No such file or directory");
        }
        FsError protection = deleteProtectionResult(absolutePath);
        if (protection != null) {
            return protection;
        }
        if (isTmpPath(absolutePath)) {
            return tmpfs.deleteResult(tmpRelative(absolutePath), recursive);
        }
        MountedDrive drive = driveFor(absolutePath);
        if (drive == null) {
            return FsError.of(HostAbi.ENOENT, "No such file or directory");
        }
        return drive.filesystem().deleteResult(driveRelative(absolutePath, drive), recursive);
    }

    /**
     * Copies a file or, with {@code recursive}, a directory tree. An existing destination
     * directory receives the source inside it, like {@code cp}.
     */
    public synchronized String copy(String sourceInput, String destinationInput, boolean recursive) {
        FsError error = copyResult(sourceInput, destinationInput, recursive);
        return error == null ? null : error.message();
    }

    /** Typed variant of {@link #copy(String, String, boolean)}. */
    public synchronized FsError copyResult(String sourceInput, String destinationInput, boolean recursive) {
        String source = resolveLocked(sourceInput);
        if (!existsLocked(source)) {
            return FsError.of(HostAbi.ENOENT,
                    "cannot stat '" + sourceInput + "': No such file or directory");
        }
        String destination = resolveLocked(destinationInput);
        if (isDirectoryLocked(destination)) {
            destination = joinAbsolute(destination, basename(source));
        }
        if (source.equals(destination)) {
            return FsError.of(HostAbi.EINVAL, "are the same file");
        }
        return copyAbsResultLocked(source, destination, recursive, 0);
    }

    private FsError copyAbsResultLocked(String source, String destination, boolean recursive, int depth) {
        if (depth > MAX_COPY_DEPTH) {
            return FsError.of(HostAbi.EINVAL, "Too many levels of symbolic links");
        }
        if (!existsLocked(source)) {
            return FsError.of(HostAbi.ENOENT,
                    "cannot stat '" + source + "': No such file or directory");
        }
        if (isDirectoryLocked(source)) {
            if (source.equals("/")) {
                return FsError.of(HostAbi.EINVAL, "Cannot copy the root directory");
            }
            if (!recursive) {
                return FsError.of(HostAbi.EISDIR, "Is a directory (use -r)");
            }
            if (isSameOrDescendant(destination, source)) {
                return FsError.of(HostAbi.EINVAL, "Cannot copy a directory into itself");
            }
            if (isSystemDir(destination) || isSystemFile(destination)) {
                return FsError.of(HostAbi.EROFS, "Read-only file system");
            }
            if (existsLocked(destination) && !isDirectoryLocked(destination)) {
                return FsError.of(HostAbi.ENOTDIR, "Not a directory");
            }
            FsError mkdirError = mkdirAbsResultLocked(destination, true);
            if (mkdirError != null) {
                return mkdirError;
            }
            List<VirtualFileSystem.Entry> entries = listAbsLocked(source);
            if (entries == null) {
                return FsError.of(HostAbi.ENOTDIR, "Not a directory");
            }
            for (VirtualFileSystem.Entry entry : entries) {
                String childSource = joinAbsolute(source, entry.name());
                String childDestination = joinAbsolute(destination, entry.name());
                FsError error = copyAbsResultLocked(childSource, childDestination, true, depth + 1);
                if (error != null) {
                    return error;
                }
            }
            return null;
        }
        if (isDirectoryLocked(destination)) {
            return FsError.of(HostAbi.EISDIR, "Is a directory");
        }
        byte[] data = readAbsLocked(source);
        if (data == null) {
            return FsError.of(HostAbi.EIO, "cannot read '" + source + "'");
        }
        return writeAbsResultLocked(destination, data);
    }

    private static boolean isSameOrDescendant(String path, String ancestor) {
        if (ancestor.equals("/")) {
            return true;
        }
        return path.equals(ancestor) || path.startsWith(ancestor + "/");
    }

    /** Moves or renames a file or directory, including across different drives. */
    public synchronized String move(String sourceInput, String destinationInput) {
        FsError error = moveResult(sourceInput, destinationInput);
        return error == null ? null : error.message();
    }

    /** Typed variant of {@link #move(String, String)}. */
    public synchronized FsError moveResult(String sourceInput, String destinationInput) {
        String source = resolveLocked(sourceInput);
        if (!existsLocked(source)) {
            return FsError.of(HostAbi.ENOENT,
                    "cannot stat '" + sourceInput + "': No such file or directory");
        }
        FsError protection = deleteProtectionResult(source);
        if (protection != null) {
            return protection;
        }
        String destination = resolveLocked(destinationInput);
        if (isDirectoryLocked(destination)) {
            destination = joinAbsolute(destination, basename(source));
        }
        if (source.equals(destination)) {
            return FsError.of(HostAbi.EINVAL, "are the same file");
        }
        if (isDirectoryLocked(source) && isSameOrDescendant(destination, source)) {
            return FsError.of(HostAbi.EINVAL, "Cannot move a directory into itself");
        }
        FsError copyError = copyAbsResultLocked(source, destination, true, 0);
        if (copyError != null) {
            return copyError;
        }
        FsError deleteError = deleteAbsResultLocked(source, true);
        if (deleteError != null) {
            return deleteError;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // Storage totals, mounts and host API helpers
    // ------------------------------------------------------------------

    public synchronized int capacityBytes() {
        int total = 0;
        for (MountedDrive drive : drives) {
            total += drive.filesystem().capacityBytes();
        }
        return total;
    }

    public synchronized int usedBytes() {
        int total = 0;
        for (MountedDrive drive : drives) {
            total += drive.filesystem().usedBytes();
        }
        return total;
    }

    public synchronized boolean hasStorage() {
        return !drives.isEmpty();
    }

    public synchronized List<MountStatus> mounts() {
        List<MountStatus> result = new ArrayList<>();
        for (MountedDrive drive : drives) {
            result.add(new MountStatus(drive.mountName(), drive.mountPath(), drive.type().id(),
                    drive.slot(), drive.filesystem().usedBytes(), drive.filesystem().capacityBytes()));
        }
        result.add(new MountStatus("tmpfs", TMP_PATH, "tmpfs", -1, tmpfs.usedBytes(), tmpfs.capacityBytes()));
        return result;
    }

    /** Files listed by the {@code env.fs_count} / {@code env.fs_list} host API. */
    public synchronized List<String> listAllFiles() {
        List<String> files = new ArrayList<>();
        for (MountedDrive drive : drives) {
            collectFiles(drive.filesystem(), "/", drive.mountPath(), files);
            if (files.size() >= MAX_HOST_FILES) {
                break;
            }
        }
        if (files.size() < MAX_HOST_FILES) {
            collectFiles(tmpfs, "/", TMP_PATH, files);
        }
        if (files.size() < MAX_HOST_FILES) {
            for (String rom : Rom.list()) {
                files.add("/bin/" + rom);
            }
        }
        Collections.sort(files);
        return files;
    }

    private static void collectFiles(VirtualFileSystem filesystem, String fsDirectory, String prefix, List<String> out) {
        if (out.size() >= MAX_HOST_FILES) {
            return;
        }
        List<VirtualFileSystem.Entry> entries = filesystem.list(fsDirectory);
        if (entries == null) {
            return;
        }
        for (VirtualFileSystem.Entry entry : entries) {
            String childFs = fsDirectory.equals("/") ? "/" + entry.name() : fsDirectory + "/" + entry.name();
            String childPath = joinAbsolute(prefix, entry.name());
            if (entry.directory()) {
                collectFiles(filesystem, childFs, childPath, out);
            } else {
                out.add(childPath);
            }
            if (out.size() >= MAX_HOST_FILES) {
                return;
            }
        }
    }

    public synchronized void clearTmpfs() {
        tmpfs.clear();
        tmpfs.clearDirty();
    }

    public synchronized int tmpfsUsedBytes() {
        return tmpfs.usedBytes();
    }

    public synchronized int tmpfsCapacityBytes() {
        return tmpfs.capacityBytes();
    }
}
