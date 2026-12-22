package com.example.wasmtest.computer;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A small in-memory filesystem stored on one physical drive (USB flash, SSD or HDD).
 * Paths are absolute and POSIX-like; file contents are arbitrary bytes. Pure Java and
 * thread safe so background WebAssembly programs can use it.
 */
public final class VirtualFileSystem {
    public static final int KIB = 1024;
    public static final int MIB = 1024 * KIB;
    public static final int FLASH_CAPACITY = 2 * MIB;
    /** BIOS firmware ships on the same physical flash module as a regular USB flash drive. */
    public static final int BIOS_FLASH_CAPACITY = FLASH_CAPACITY;
    public static final int SSD_CAPACITY = 8 * MIB;
    public static final int HDD_CAPACITY = 32 * MIB;
    public static final int MAX_FILE_SIZE = 8 * MIB;
    public static final int MAX_NAME_LENGTH = 32;
    public static final int MAX_PATH_LENGTH = 160;
    public static final int MAX_DEPTH = 16;
    public static final int MAX_CHILDREN = 256;
    public static final int MAX_NODES = 4096;

    private static final int SERIAL_MAGIC = 0x57465331; // "WFS1"
    private static final int MAX_SERIAL_NODES = 4096;
    private static final int MAX_SERIAL_CHILDREN = 256;

    public record Entry(String name, boolean directory, int size) {
    }

    private static final class Node {
        boolean directory;
        byte[] data = new byte[0];
        Map<String, Node> children;

        private Node(boolean directory) {
            this.directory = directory;
            if (directory) {
                this.children = new LinkedHashMap<>();
            }
        }
    }

    private final Node root = new Node(true);
    private int capacityBytes;
    private boolean dirty;

    public VirtualFileSystem(int capacityBytes) {
        this.capacityBytes = Math.max(0, capacityBytes);
    }

    public static boolean isValidName(String name) {
        if (name == null || name.isEmpty() || name.length() > MAX_NAME_LENGTH) {
            return false;
        }
        if (name.equals(".") || name.equals("..")) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.' || c == '+';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** Public normalisation helper for menus and tests. */
    public static String normalizePath(String path) {
        return normalize(path);
    }

    /** Normalises a single-drive path to an absolute path with no "." or ".." segments. */
    private static String normalize(String path) {
        if (path == null || path.isEmpty()) {
            path = "/";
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

    private static String[] segments(String normalizedPath) {
        if (normalizedPath.equals("/")) {
            return new String[0];
        }
        return normalizedPath.substring(1).split("/");
    }

    private static FsError validateNewPath(String normalizedPath) {
        if (normalizedPath.length() > MAX_PATH_LENGTH) {
            return FsError.of(HostAbi.ENAMETOOLONG,
                    "Path too long (max " + MAX_PATH_LENGTH + " chars)");
        }
        String[] parts = segments(normalizedPath);
        if (parts.length > MAX_DEPTH) {
            return FsError.of(HostAbi.ENAMETOOLONG,
                    "Path too deep (max " + MAX_DEPTH + " levels)");
        }
        for (String part : parts) {
            if (!isValidName(part)) {
                int code = part.length() > MAX_NAME_LENGTH ? HostAbi.ENAMETOOLONG : HostAbi.EINVAL;
                return FsError.of(code, "Invalid file name '" + part
                        + "' (allowed: letters, digits, _ - . + ; max "
                        + MAX_NAME_LENGTH + " chars)");
            }
        }
        return null;
    }

    private Node find(String normalizedPath) {
        if (normalizedPath.equals("/")) {
            return root;
        }
        Node current = root;
        for (String segment : segments(normalizedPath)) {
            if (!current.directory) {
                return null;
            }
            current = current.children.get(segment);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    public synchronized boolean exists(String path) {
        return find(normalize(path)) != null;
    }

    public synchronized boolean isDirectory(String path) {
        Node node = find(normalize(path));
        return node != null && node.directory;
    }

    public synchronized boolean isFile(String path) {
        Node node = find(normalize(path));
        return node != null && !node.directory;
    }

    public synchronized int size(String path) {
        Node node = find(normalize(path));
        return node != null && !node.directory ? node.data.length : 0;
    }

    public synchronized byte[] readFile(String path) {
        Node node = find(normalize(path));
        if (node == null || node.directory) {
            return null;
        }
        return node.data.clone();
    }

    /**
     * Creates or overwrites a file.
     *
     * @return {@code null} on success or a human readable error message.
     */
    public synchronized String writeFile(String path, byte[] data) {
        FsError error = writeFileResult(path, data);
        return error == null ? null : error.message();
    }

    /** Typed variant of {@link #writeFile(String, byte[])}. */
    public synchronized FsError writeFileResult(String path, byte[] data) {
        String normalized = normalize(path);
        if (normalized.equals("/")) {
            return FsError.of(HostAbi.EISDIR, "Is a directory");
        }
        FsError invalid = validateNewPath(normalized);
        if (invalid != null) {
            return invalid;
        }
        byte[] bytes = data == null ? new byte[0] : data;
        if (bytes.length > MAX_FILE_SIZE) {
            return FsError.of(HostAbi.EFBIG,
                    "File too large (max " + MAX_FILE_SIZE + " bytes)");
        }
        String[] parts = segments(normalized);
        Node directory = root;
        for (int i = 0; i < parts.length - 1; i++) {
            Node child = directory.children.get(parts[i]);
            if (child == null) {
                return FsError.of(HostAbi.ENOENT, "No such file or directory");
            }
            if (!child.directory) {
                return FsError.of(HostAbi.ENOTDIR, "Not a directory");
            }
            directory = child;
        }
        String name = parts[parts.length - 1];
        Node existing = directory.children.get(name);
        if (existing != null && existing.directory) {
            return FsError.of(HostAbi.EISDIR, "Is a directory");
        }
        if (existing == null) {
            if (directory.children.size() >= MAX_CHILDREN) {
                return FsError.of(HostAbi.ENOSPC,
                        "Directory full (max " + MAX_CHILDREN + " entries)");
            }
            if (countNodes(root) >= MAX_NODES) {
                return FsError.of(HostAbi.ENOSPC, "Filesystem full (too many entries)");
            }
        }
        int oldSize = existing == null ? 0 : existing.data.length;
        int newUsed = usedBytes() - oldSize + bytes.length;
        if (newUsed > capacityBytes) {
            return FsError.of(HostAbi.ENOSPC,
                    "Disk full (" + newUsed + " > " + capacityBytes + " bytes)");
        }
        if (existing == null) {
            existing = new Node(false);
            directory.children.put(name, existing);
        }
        existing.data = bytes.clone();
        dirty = true;
        return null;
    }

    /** Result of a range read: {@code data} is the requested slice, {@code error} is {@code null} on success. */
    public record RangeRead(byte[] data, FsError error) {
        public boolean ok() {
            return error == null;
        }
    }

    /**
     * Reads at most {@code length} bytes starting at {@code offset} without copying the whole
     * file. Returns fewer bytes at end-of-file and an empty slice when {@code offset} is at or
     * past the end.
     */
    public synchronized RangeRead readRange(String path, long offset, int length) {
        if (offset < 0 || length < 0) {
            return new RangeRead(new byte[0], FsError.of(HostAbi.EINVAL, "Invalid range"));
        }
        Node node = find(normalize(path));
        if (node == null) {
            return new RangeRead(new byte[0], FsError.of(HostAbi.ENOENT, "No such file or directory"));
        }
        if (node.directory) {
            return new RangeRead(new byte[0], FsError.of(HostAbi.EISDIR, "Is a directory"));
        }
        if (offset >= node.data.length || length == 0) {
            return new RangeRead(new byte[0], null);
        }
        int start = (int) offset;
        int count = Math.min(length, node.data.length - start);
        return new RangeRead(Arrays.copyOfRange(node.data, start, start + count), null);
    }

    /** Result of a range read into a caller-supplied buffer. */
    public record RangeReadInto(int length, FsError error) {
        public boolean ok() {
            return error == null;
        }
    }

    /**
     * Reads at most {@code length} bytes into {@code dst[dstOffset..]} without allocating a
     * temporary file-sized array.
     */
    public synchronized RangeReadInto readRangeInto(String path, long offset, byte[] dst,
                                                     int dstOffset, int length) {
        if (offset < 0 || length < 0 || dst == null || dstOffset < 0
                || dstOffset + length > dst.length) {
            return new RangeReadInto(0, FsError.of(HostAbi.EINVAL, "Invalid range"));
        }
        Node node = find(normalize(path));
        if (node == null) {
            return new RangeReadInto(0, FsError.of(HostAbi.ENOENT, "No such file or directory"));
        }
        if (node.directory) {
            return new RangeReadInto(0, FsError.of(HostAbi.EISDIR, "Is a directory"));
        }
        if (offset >= node.data.length || length == 0) {
            return new RangeReadInto(0, null);
        }
        int start = (int) offset;
        int count = Math.min(length, node.data.length - start);
        System.arraycopy(node.data, start, dst, dstOffset, count);
        return new RangeReadInto(count, null);
    }

    /**
     * Writes {@code data} at {@code offset} without reading the whole file. A write fully inside
     * the existing size is copied in place; extending the file allocates the new size once and
     * zero-fills the gap. The file itself must already exist (create it via {@link #writeFile}).
     */
    public synchronized FsError writeRange(String path, long offset, byte[] data) {
        if (offset < 0) {
            return FsError.of(HostAbi.EINVAL, "Invalid range");
        }
        Node node = find(normalize(path));
        if (node == null) {
            return FsError.of(HostAbi.ENOENT, "No such file or directory");
        }
        if (node.directory) {
            return FsError.of(HostAbi.EISDIR, "Is a directory");
        }
        byte[] payload = data == null ? new byte[0] : data;
        if (payload.length == 0) {
            return null;
        }
        long end = offset + payload.length;
        if (end > MAX_FILE_SIZE) {
            return FsError.of(HostAbi.EFBIG,
                    "File too large (max " + MAX_FILE_SIZE + " bytes)");
        }
        int oldLength = node.data.length;
        int newLength = (int) Math.max(oldLength, end);
        if (newLength != oldLength) {
            int newUsed = usedBytes() - oldLength + newLength;
            if (newUsed > capacityBytes) {
                return FsError.of(HostAbi.ENOSPC,
                        "Disk full (" + newUsed + " > " + capacityBytes + " bytes)");
            }
            node.data = Arrays.copyOf(node.data, newLength);
        }
        System.arraycopy(payload, 0, node.data, (int) offset, payload.length);
        dirty = true;
        return null;
    }

    private static int countNodes(Node node) {
        if (!node.directory) {
            return 1;
        }
        int total = 1;
        for (Node child : node.children.values()) {
            total += countNodes(child);
        }
        return total;
    }

    /**
     * Creates a directory. With {@code parents} missing parent directories are created too.
     *
     * @return {@code null} on success or a human readable error message.
     */
    public synchronized String mkdir(String path, boolean parents) {
        FsError error = mkdirResult(path, parents);
        return error == null ? null : error.message();
    }

    /** Typed variant of {@link #mkdir(String, boolean)}. */
    public synchronized FsError mkdirResult(String path, boolean parents) {
        String normalized = normalize(path);
        if (normalized.equals("/")) {
            return parents ? null : FsError.of(HostAbi.EEXIST, "File exists");
        }
        FsError invalid = validateNewPath(normalized);
        if (invalid != null) {
            return invalid;
        }
        String[] parts = segments(normalized);
        Node directory = root;
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            Node child = directory.children.get(part);
            if (child == null) {
                if (!parents && i < parts.length - 1) {
                    return FsError.of(HostAbi.ENOENT, "No such file or directory");
                }
                if (directory.children.size() >= MAX_CHILDREN) {
                    return FsError.of(HostAbi.ENOSPC,
                            "Directory full (max " + MAX_CHILDREN + " entries)");
                }
                if (countNodes(root) >= MAX_NODES) {
                    return FsError.of(HostAbi.ENOSPC, "Filesystem full (too many entries)");
                }
                child = new Node(true);
                directory.children.put(part, child);
                dirty = true;
            } else if (!child.directory) {
                return i == parts.length - 1
                        ? FsError.of(HostAbi.EEXIST, "File exists")
                        : FsError.of(HostAbi.ENOTDIR, "Not a directory");
            } else if (i == parts.length - 1 && !parents) {
                return FsError.of(HostAbi.EEXIST, "File exists");
            }
            directory = child;
        }
        return null;
    }

    /**
     * Removes a file or directory.
     *
     * @return {@code null} on success or a human readable error message.
     */
    public synchronized String delete(String path, boolean recursive) {
        FsError error = deleteResult(path, recursive);
        return error == null ? null : error.message();
    }

    /** Typed variant of {@link #delete(String, boolean)}. */
    public synchronized FsError deleteResult(String path, boolean recursive) {
        String normalized = normalize(path);
        if (normalized.equals("/")) {
            return FsError.of(HostAbi.EBUSY, "Cannot remove root directory");
        }
        String[] parts = segments(normalized);
        Node directory = root;
        for (int i = 0; i < parts.length - 1; i++) {
            Node child = directory.children.get(parts[i]);
            if (child == null) {
                return FsError.of(HostAbi.ENOENT, "No such file or directory");
            }
            if (!child.directory) {
                return FsError.of(HostAbi.ENOTDIR, "Not a directory");
            }
            directory = child;
        }
        String name = parts[parts.length - 1];
        Node target = directory.children.get(name);
        if (target == null) {
            return FsError.of(HostAbi.ENOENT, "No such file or directory");
        }
        if (target.directory && !target.children.isEmpty() && !recursive) {
            return FsError.of(HostAbi.ENOTEMPTY, "Directory not empty");
        }
        directory.children.remove(name);
        dirty = true;
        return null;
    }

    /**
     * Renames a file or directory inside its current parent directory.
     *
     * @return {@code null} on success or a human readable error message.
     */
    public synchronized String rename(String path, String newName) {
        FsError error = renameResult(path, newName);
        return error == null ? null : error.message();
    }

    /** Typed variant of {@link #rename(String, String)}. */
    public synchronized FsError renameResult(String path, String newName) {
        String normalized = normalize(path);
        if (normalized.equals("/")) {
            return FsError.of(HostAbi.EBUSY, "Cannot rename root directory");
        }
        if (!isValidName(newName)) {
            int code = newName != null && newName.length() > MAX_NAME_LENGTH
                    ? HostAbi.ENAMETOOLONG : HostAbi.EINVAL;
            return FsError.of(code, "Invalid file name '" + newName
                    + "' (allowed: letters, digits, _ - . + ; max "
                    + MAX_NAME_LENGTH + " chars)");
        }
        String parentPath = dirname(normalized);
        String oldName = basename(normalized);
        String targetPath = childPath(parentPath, newName);
        FsError invalid = validateNewPath(targetPath);
        if (invalid != null) {
            return invalid;
        }
        Node directory = find(parentPath);
        if (directory == null || !directory.directory) {
            return FsError.of(HostAbi.ENOENT, "No such file or directory");
        }
        Node target = directory.children.get(oldName);
        if (target == null) {
            return FsError.of(HostAbi.ENOENT, "No such file or directory");
        }
        if (oldName.equals(newName)) {
            return null;
        }
        if (directory.children.containsKey(newName)) {
            return FsError.of(HostAbi.EEXIST, "File exists");
        }
        directory.children.remove(oldName);
        directory.children.put(newName, target);
        dirty = true;
        return null;
    }

    /** Lists entries of a directory sorted by name, or {@code null} when not a directory. */
    public synchronized List<Entry> list(String path) {
        Node node = find(normalize(path));
        if (node == null || !node.directory) {
            return null;
        }
        List<Entry> entries = new ArrayList<>(node.children.size());
        for (Map.Entry<String, Node> entry : node.children.entrySet()) {
            Node child = entry.getValue();
            entries.add(new Entry(entry.getKey(), child.directory, child.directory ? 0 : child.data.length));
        }
        entries.sort(Comparator.comparing(Entry::name));
        return entries;
    }

    public synchronized int usedBytes() {
        return usedBytes(root);
    }

    private static int usedBytes(Node node) {
        if (!node.directory) {
            return node.data.length;
        }
        int total = 0;
        for (Node child : node.children.values()) {
            total += usedBytes(child);
        }
        return total;
    }

    public synchronized int capacityBytes() {
        return capacityBytes;
    }

    public synchronized void setCapacity(int capacityBytes) {
        this.capacityBytes = Math.max(0, capacityBytes);
    }

    public synchronized boolean isDirty() {
        return dirty;
    }

    public synchronized void markDirty() {
        dirty = true;
    }

    public synchronized void clearDirty() {
        dirty = false;
    }

    public synchronized void clear() {
        root.children.clear();
        root.data = new byte[0];
        dirty = true;
    }

    // ------------------------------------------------------------------
    // Binary serialization for item NBT
    // ------------------------------------------------------------------

    public synchronized byte[] serialize() {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(SERIAL_MAGIC);
            int[] nodeBudget = {MAX_SERIAL_NODES};
            writeNode(out, root, 0, nodeBudget);
            out.flush();
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void writeNode(DataOutputStream out, Node node, int depth, int[] nodeBudget) throws IOException {
        if (depth > MAX_DEPTH || --nodeBudget[0] < 0) {
            throw new IOException("Filesystem image is too large or too deep");
        }
        if (node.directory) {
            out.writeByte(0);
            out.writeInt(node.children.size());
            for (Map.Entry<String, Node> entry : node.children.entrySet()) {
                out.writeUTF(entry.getKey());
                writeNode(out, entry.getValue(), depth + 1, nodeBudget);
            }
        } else {
            out.writeByte(1);
            out.writeInt(node.data.length);
            out.write(node.data);
        }
    }

    public static VirtualFileSystem deserialize(byte[] blob, int capacityBytes) {
        if (blob == null || blob.length < 4) {
            throw new IllegalArgumentException("Empty filesystem image");
        }
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(blob))) {
            int magic = in.readInt();
            if (magic != SERIAL_MAGIC) {
                throw new IllegalArgumentException("Unsupported filesystem image");
            }
            int[] nodeBudget = {MAX_SERIAL_NODES};
            int[] byteBudget = {Math.max(0, capacityBytes)};
            Node parsedRoot = readNode(in, 0, nodeBudget, byteBudget, "");
            if (!parsedRoot.directory) {
                throw new IllegalArgumentException("Filesystem root is not a directory");
            }
            if (in.read() != -1) {
                throw new IllegalArgumentException("Trailing bytes in filesystem image");
            }
            VirtualFileSystem fs = new VirtualFileSystem(capacityBytes);
            fs.root.children.putAll(parsedRoot.children);
            return fs;
        } catch (IOException e) {
            throw new IllegalArgumentException("Corrupt filesystem image", e);
        }
    }

    private static Node readNode(DataInputStream in, int depth, int[] nodeBudget, int[] byteBudget, String parentPath)
            throws IOException {
        if (depth > MAX_DEPTH || --nodeBudget[0] < 0) {
            throw new IOException("Filesystem image is too large or too deep");
        }
        int type = in.readUnsignedByte();
        if (type == 0) {
            int count = in.readInt();
            if (count < 0 || count > MAX_SERIAL_CHILDREN) {
                throw new IOException("Invalid directory entry count");
            }
            Node directory = new Node(true);
            for (int i = 0; i < count; i++) {
                String name = in.readUTF();
                if (!isValidName(name) || directory.children.containsKey(name)) {
                    throw new IOException("Invalid directory entry name");
                }
                String childPath = parentPath + "/" + name;
                if (childPath.length() > MAX_PATH_LENGTH) {
                    throw new IOException("Path too long in filesystem image");
                }
                directory.children.put(name,
                        readNode(in, depth + 1, nodeBudget, byteBudget, childPath));
            }
            return directory;
        }
        if (type == 1) {
            int length = in.readInt();
            if (length < 0 || length > MAX_FILE_SIZE) {
                throw new IOException("Invalid file size");
            }
            if (length > byteBudget[0]) {
                throw new IOException("Filesystem image exceeds drive capacity");
            }
            byteBudget[0] -= length;
            byte[] data = in.readNBytes(length);
            if (data.length != length) {
                throw new IOException("Truncated file data");
            }
            Node file = new Node(false);
            file.data = data;
            return file;
        }
        throw new IOException("Unknown filesystem node type");
    }

    /** Builds a normalised child path from a directory path and a single file/folder name. */
    public static String childPath(String directory, String name) {
        String dir = normalize(directory);
        if (dir.equals("/")) {
            return "/" + name;
        }
        return dir + "/" + name;
    }

    /**
     * Converts a local OS file name into a valid drive name for drag-and-drop uploads.
     * Characters outside the allowed set are replaced with underscores; names longer than
     * {@link #MAX_NAME_LENGTH} are shortened while keeping a short extension when possible.
     */
    public static String sanitizeName(String raw) {
        String source = raw == null ? "" : raw.trim();
        StringBuilder builder = new StringBuilder(source.length());
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.' || c == '+';
            builder.append(ok ? c : '_');
        }
        String name = builder.toString();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            name = "file";
        }
        if (name.length() > MAX_NAME_LENGTH) {
            int dot = name.lastIndexOf('.');
            String extension = dot > 0 && name.length() - dot <= 8 ? name.substring(dot) : "";
            String base = extension.isEmpty() ? name : name.substring(0, dot);
            int keep = Math.max(1, MAX_NAME_LENGTH - extension.length());
            name = base.substring(0, Math.min(base.length(), keep)) + extension;
        }
        return name;
    }

    /** Normalises an editor file name and adds ".wat" when it has no extension. */
    public static String editorFileName(String raw) {
        String name = raw == null ? "" : raw.trim();
        if (name.isEmpty()) {
            name = "main.wat";
        }
        int slash = name.lastIndexOf('/');
        String base = slash >= 0 ? name.substring(slash + 1) : name;
        if (!base.contains(".")) {
            name = name + ".wat";
        }
        return name;
    }

    public static String basename(String normalizedPath) {
        if (normalizedPath == null || normalizedPath.equals("/") || normalizedPath.isEmpty()) {
            return normalizedPath == null ? "" : normalizedPath;
        }
        int slash = normalizedPath.lastIndexOf('/');
        return slash >= 0 ? normalizedPath.substring(slash + 1) : normalizedPath;
    }

    public static String dirname(String normalizedPath) {
        if (normalizedPath == null || normalizedPath.equals("/") || normalizedPath.isEmpty()) {
            return "/";
        }
        int slash = normalizedPath.lastIndexOf('/');
        return slash <= 0 ? "/" : normalizedPath.substring(0, slash);
    }
}
