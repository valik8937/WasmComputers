package com.example.wasmtest.computer;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Open-file descriptor table for one top-level program run.
 *
 * <p>Descriptors are small integers resolved against absolute paths inside the shared
 * {@link ComputerFilesystem}, so later working-directory changes never move an open file.
 * Reads and writes go straight through the filesystem (files are at most
 * {@link VirtualFileSystem#MAX_FILE_SIZE} bytes, so read-modify-write is cheap) and are
 * therefore visible immediately, without buffered data being lost on cancellation.
 * {@link #closeAll()} is called when the outermost run finishes or is cancelled.</p>
 */
public final class FdTable {
    /** {@code fs_open} flag: open for reading. */
    public static final int OPEN_READ = 1;
    /** {@code fs_open} flag: open for writing. */
    public static final int OPEN_WRITE = 2;
    /** {@code fs_open} flag: create the file when missing. */
    public static final int OPEN_CREATE = 4;
    /** {@code fs_open} flag: truncate an existing file to zero length. */
    public static final int OPEN_TRUNC = 8;
    /** {@code fs_open} flag: every write goes to end-of-file. */
    public static final int OPEN_APPEND = 16;

    /** {@code fs_seek} whence: absolute position. */
    public static final int SEEK_SET = 0;
    /** {@code fs_seek} whence: relative to the current position. */
    public static final int SEEK_CUR = 1;
    /** {@code fs_seek} whence: relative to end-of-file. */
    public static final int SEEK_END = 2;

    public static final int MAX_FDS = 64;

    private static final class Entry {
        final String absolutePath;
        final boolean readable;
        final boolean writable;
        final boolean append;
        long position;

        Entry(String absolutePath, boolean readable, boolean writable, boolean append, long position) {
            this.absolutePath = absolutePath;
            this.readable = readable;
            this.writable = writable;
            this.append = append;
            this.position = position;
        }
    }

    private final ComputerFilesystem filesystem;
    private final Map<Integer, Entry> entries = new HashMap<>();
    private boolean closed;

    public FdTable(ComputerFilesystem filesystem) {
        this.filesystem = filesystem;
    }

    /**
     * Opens a path (absolute or relative to the current working directory).
     *
     * @return a descriptor {@code >= 0}, or {@code -1} on error (missing file without
     *         {@code CREATE}, directory, read-only location, table closed/full, bad flags).
     */
    public synchronized int open(String path, int flags) {
        if (closed || path == null || path.isEmpty()) {
            return -1;
        }
        boolean readable = (flags & OPEN_READ) != 0;
        boolean writable = (flags & OPEN_WRITE) != 0;
        if (!readable && !writable) {
            return -1;
        }
        String absolute = filesystem.resolve(path);
        if (filesystem.isDirectory(absolute)) {
            return -1;
        }
        boolean exists = filesystem.isFile(absolute);
        if (!exists) {
            if ((flags & OPEN_CREATE) == 0 || !writable || !filesystem.isWritable(absolute)) {
                return -1;
            }
            if (filesystem.writeFile(absolute, new byte[0]) != null) {
                return -1;
            }
            exists = true;
        }
        if (writable && !filesystem.isWritable(absolute)) {
            return -1;
        }
        if ((flags & OPEN_TRUNC) != 0 && writable
                && filesystem.writeFile(absolute, new byte[0]) != null) {
            return -1;
        }
        int fd = allocate();
        if (fd < 0) {
            return -1;
        }
        boolean append = (flags & OPEN_APPEND) != 0;
        long position = append || (flags & OPEN_TRUNC) != 0 ? filesystem.size(absolute) : 0L;
        entries.put(fd, new Entry(absolute, readable, writable, append, position));
        return fd;
    }

    private int allocate() {
        for (int fd = 0; fd < MAX_FDS; fd++) {
            if (!entries.containsKey(fd)) {
                return fd;
            }
        }
        return -1;
    }

    /**
     * Reads up to {@code length} bytes at the current position.
     *
     * @return the bytes read (empty at end-of-file), or {@code null} on error.
     */
    public synchronized byte[] read(int fd, int length) {
        Entry entry = entries.get(fd);
        if (entry == null || !entry.readable || length < 0) {
            return null;
        }
        byte[] data = filesystem.readFile(entry.absolutePath);
        if (data == null) {
            return null;
        }
        if (entry.position >= data.length) {
            return new byte[0];
        }
        int end = (int) Math.min(data.length, entry.position + length);
        byte[] result = Arrays.copyOfRange(data, (int) entry.position, end);
        entry.position = end;
        return result;
    }

    /**
     * Writes data at the current position (or at end-of-file in append mode), padding with
     * zero bytes when seeking past end-of-file.
     *
     * @return the number of bytes written, or {@code -1} on error.
     */
    public synchronized int write(int fd, byte[] data) {
        Entry entry = entries.get(fd);
        if (entry == null || !entry.writable) {
            return -1;
        }
        byte[] payload = data == null ? new byte[0] : data;
        byte[] current = filesystem.readFile(entry.absolutePath);
        if (current == null) {
            current = new byte[0];
        }
        long position = entry.append ? current.length : entry.position;
        long newLength = Math.max((long) current.length, position + payload.length);
        if (newLength > VirtualFileSystem.MAX_FILE_SIZE) {
            return -1;
        }
        byte[] combined = new byte[(int) newLength];
        System.arraycopy(current, 0, combined, 0, current.length);
        System.arraycopy(payload, 0, combined, (int) position, payload.length);
        if (filesystem.writeFile(entry.absolutePath, combined) != null) {
            return -1;
        }
        entry.position = position + payload.length;
        return payload.length;
    }

    /**
     * Moves the file position.
     *
     * @return the new absolute position, or {@code -1} on error (bad fd/whence/negative result).
     */
    public synchronized long seek(int fd, long offset, int whence) {
        Entry entry = entries.get(fd);
        if (entry == null) {
            return -1;
        }
        long base = switch (whence) {
            case SEEK_SET -> 0L;
            case SEEK_CUR -> entry.position;
            case SEEK_END -> filesystem.size(entry.absolutePath);
            default -> -1L;
        };
        if (base < 0) {
            return -1;
        }
        long next = base + offset;
        if (next < 0) {
            return -1;
        }
        entry.position = next;
        return next;
    }

    /** Closes one descriptor. @return {@code true} when the descriptor existed. */
    public synchronized boolean close(int fd) {
        return entries.remove(fd) != null;
    }

    /** Closes every descriptor; called when the outermost run ends or is cancelled. */
    public synchronized void closeAll() {
        entries.clear();
        closed = true;
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized boolean isClosed() {
        return closed;
    }
}
