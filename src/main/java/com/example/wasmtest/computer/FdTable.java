package com.example.wasmtest.computer;

import java.util.HashMap;
import java.util.Map;

/**
 * Open-file descriptor table for one top-level program run.
 *
 * <p>Descriptors are small integers resolved against absolute paths inside the shared
 * {@link ComputerFilesystem}, so later working-directory changes never move an open file.
 * Reads and writes go through the filesystem's range I/O, so a read or write only touches
 * the requested byte range instead of copying the whole file. {@link #closeAll()} is called
 * when the outermost run finishes or is cancelled.</p>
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

    private static final int VALID_FLAGS = OPEN_READ | OPEN_WRITE | OPEN_CREATE | OPEN_TRUNC | OPEN_APPEND;

    /** {@code fs_seek} whence: absolute position. */
    public static final int SEEK_SET = 0;
    /** {@code fs_seek} whence: relative to the current position. */
    public static final int SEEK_CUR = 1;
    /** {@code fs_seek} whence: relative to end-of-file. */
    public static final int SEEK_END = 2;

    public static final int MAX_FDS = 64;

    /** Result of opening a path: a descriptor or a typed error. */
    public record OpenResult(int fd, FsError error) {
        public boolean ok() {
            return error == null;
        }
    }

    /** Result of a read: bytes read or a typed error. */
    public record ReadResult(byte[] data, FsError error) {
        public boolean ok() {
            return error == null;
        }
    }

    /** Result of a read into a caller-supplied buffer. */
    public record ReadIntoResult(int length, FsError error) {
        public boolean ok() {
            return error == null;
        }
    }

    /** Result of a write: bytes written or a typed error. */
    public record WriteResult(int written, FsError error) {
        public boolean ok() {
            return error == null;
        }
    }

    /** Result of a seek: new absolute position or a typed error. */
    public record SeekResult(long position, FsError error) {
        public boolean ok() {
            return error == null;
        }
    }

    private static final class Entry {
        final String absolutePath;
        final boolean readable;
        final boolean writable;
        final boolean append;
        final Object owner;
        long position;

        Entry(String absolutePath, boolean readable, boolean writable, boolean append,
              Object owner, long position) {
            this.absolutePath = absolutePath;
            this.readable = readable;
            this.writable = writable;
            this.append = append;
            this.owner = owner;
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
     * @return a descriptor {@code >= 0}, or {@code -1} on error
     */
    public synchronized int open(String path, int flags) {
        OpenResult result = openResult(path, flags);
        return result.ok() ? result.fd() : -1;
    }

    /** Typed variant of {@link #open(String, int)}. */
    public synchronized OpenResult openResult(String path, int flags) {
        return openInternal(path, flags, null, false);
    }

    /** Legacy v1 open semantics (unknown bits ignored, CREATE/TRUNC without WRITE ignored). */
    public synchronized OpenResult openResultLegacy(String path, int flags, Object owner) {
        return openInternal(path, flags, owner, false);
    }

    /**
     * Strict extended open semantics: rejects unknown flag bits and CREATE/TRUNC without WRITE.
     * The owner token lets the runtime close a process's descriptors when it exits.
     */
    public synchronized OpenResult openResultEx(String path, int flags, Object owner) {
        return openInternal(path, flags, owner, true);
    }

    private OpenResult openInternal(String path, int flags, Object owner, boolean strict) {
        if (closed) {
            return new OpenResult(-1, FsError.of(HostAbi.EBADF, "Bad file descriptor"));
        }
        if (path == null || path.isEmpty()) {
            return new OpenResult(-1, FsError.of(HostAbi.EINVAL, "Invalid path"));
        }
        if (strict && (flags & ~VALID_FLAGS) != 0) {
            return new OpenResult(-1, FsError.of(HostAbi.EINVAL, "Invalid open flags"));
        }
        boolean readable = (flags & OPEN_READ) != 0;
        boolean writable = (flags & OPEN_WRITE) != 0;
        if (!readable && !writable) {
            return new OpenResult(-1, FsError.of(HostAbi.EINVAL, "Invalid open flags"));
        }
        if (strict && ((flags & (OPEN_CREATE | OPEN_TRUNC)) != 0) && !writable) {
            return new OpenResult(-1,
                    FsError.of(HostAbi.EINVAL, "Create/truncate requires write access"));
        }
        String absolute = filesystem.resolve(path);
        if (filesystem.isDirectory(absolute)) {
            return new OpenResult(-1, FsError.of(HostAbi.EISDIR, "Is a directory"));
        }
        boolean exists = filesystem.isFile(absolute);
        if (!exists) {
            if ((flags & OPEN_CREATE) == 0) {
                return new OpenResult(-1, FsError.of(HostAbi.ENOENT, "No such file or directory"));
            }
            if (!writable) {
                return new OpenResult(-1, FsError.of(HostAbi.EINVAL, "Create requires write access"));
            }
            if (!filesystem.isWritable(absolute)) {
                return new OpenResult(-1, FsError.of(HostAbi.EROFS, "Read-only file system"));
            }
            FsError createError = filesystem.writeFileResult(absolute, new byte[0]);
            if (createError != null) {
                return new OpenResult(-1, createError);
            }
        }
        if (writable && !filesystem.isWritable(absolute)) {
            return new OpenResult(-1, FsError.of(HostAbi.EROFS, "Read-only file system"));
        }
        if ((flags & OPEN_TRUNC) != 0 && writable) {
            FsError truncError = filesystem.writeFileResult(absolute, new byte[0]);
            if (truncError != null) {
                return new OpenResult(-1, truncError);
            }
        }
        int fd = allocate();
        if (fd < 0) {
            return new OpenResult(-1, FsError.of(HostAbi.ENOSPC, "Too many open files"));
        }
        boolean append = (flags & OPEN_APPEND) != 0;
        long position = append || (flags & OPEN_TRUNC) != 0 ? filesystem.size(absolute) : 0L;
        entries.put(fd, new Entry(absolute, readable, writable, append, owner, position));
        return new OpenResult(fd, null);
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
        ReadResult result = readResult(fd, length);
        return result.ok() ? result.data() : null;
    }

    /** Typed variant of {@link #read(int, int)}. */
    public synchronized ReadResult readResult(int fd, int length) {
        Entry entry = entries.get(fd);
        if (entry == null) {
            return new ReadResult(new byte[0], FsError.of(HostAbi.EBADF, "Bad file descriptor"));
        }
        if (!entry.readable) {
            return new ReadResult(new byte[0], FsError.of(HostAbi.EBADF, "File not open for reading"));
        }
        if (length < 0) {
            return new ReadResult(new byte[0], FsError.of(HostAbi.EINVAL, "Invalid length"));
        }
        if (length == 0) {
            return new ReadResult(new byte[0], null);
        }
        ComputerFilesystem.RangeRead range =
                filesystem.readRange(entry.absolutePath, entry.position, length);
        if (range.error() != null) {
            return new ReadResult(new byte[0], range.error());
        }
        entry.position += range.data().length;
        return new ReadResult(range.data(), null);
    }

    /**
     * Reads up to {@code length} bytes directly into {@code dst[dstOffset..]}, advancing the
     * descriptor position by the number of bytes read.
     */
    public synchronized ReadIntoResult readInto(int fd, byte[] dst, int dstOffset, int length) {
        Entry entry = entries.get(fd);
        if (entry == null) {
            return new ReadIntoResult(0, FsError.of(HostAbi.EBADF, "Bad file descriptor"));
        }
        if (!entry.readable) {
            return new ReadIntoResult(0, FsError.of(HostAbi.EBADF, "File not open for reading"));
        }
        if (length < 0 || dst == null || dstOffset < 0 || dstOffset + length > dst.length) {
            return new ReadIntoResult(0, FsError.of(HostAbi.EINVAL, "Invalid read range"));
        }
        if (length == 0) {
            return new ReadIntoResult(0, null);
        }
        ComputerFilesystem.RangeReadInto range = filesystem.readRangeInto(
                entry.absolutePath, entry.position, dst, dstOffset, length);
        if (range.error() != null) {
            return new ReadIntoResult(0, range.error());
        }
        entry.position += range.length();
        return new ReadIntoResult(range.length(), null);
    }

    /**
     * Writes data at the current position (or at end-of-file in append mode), padding with
     * zero bytes when seeking past end-of-file.
     *
     * @return the number of bytes written, or {@code -1} on error.
     */
    public synchronized int write(int fd, byte[] data) {
        WriteResult result = writeResult(fd, data);
        return result.ok() ? result.written() : -1;
    }

    /** Typed variant of {@link #write(int, byte[])}. */
    public synchronized WriteResult writeResult(int fd, byte[] data) {
        Entry entry = entries.get(fd);
        if (entry == null) {
            return new WriteResult(0, FsError.of(HostAbi.EBADF, "Bad file descriptor"));
        }
        if (!entry.writable) {
            return new WriteResult(0, FsError.of(HostAbi.EBADF, "File not open for writing"));
        }
        byte[] payload = data == null ? new byte[0] : data;
        if (payload.length == 0) {
            return new WriteResult(0, null);
        }
        long position = entry.append ? Math.max(0, filesystem.size(entry.absolutePath)) : entry.position;
        long end = position + payload.length;
        if (end > VirtualFileSystem.MAX_FILE_SIZE) {
            return new WriteResult(0, FsError.of(HostAbi.EFBIG,
                    "File too large (max " + VirtualFileSystem.MAX_FILE_SIZE + " bytes)"));
        }
        FsError error = filesystem.writeRange(entry.absolutePath, position, payload);
        if (error != null && error.code() == HostAbi.ENOENT) {
            // Preserve legacy behaviour for descriptors whose backing file disappeared:
            // recreate a sparse file with the new range.
            byte[] created = new byte[(int) end];
            System.arraycopy(payload, 0, created, (int) position, payload.length);
            error = filesystem.writeFileResult(entry.absolutePath, created);
        }
        if (error != null) {
            return new WriteResult(0, error);
        }
        entry.position = end;
        return new WriteResult(payload.length, null);
    }

    /**
     * Moves the file position.
     *
     * @return the new absolute position, or {@code -1} on error.
     */
    public synchronized long seek(int fd, long offset, int whence) {
        SeekResult result = seekResult(fd, offset, whence);
        return result.ok() ? result.position() : -1L;
    }

    /** Typed variant of {@link #seek(int, long, int)}. */
    public synchronized SeekResult seekResult(int fd, long offset, int whence) {
        Entry entry = entries.get(fd);
        if (entry == null) {
            return new SeekResult(-1L, FsError.of(HostAbi.EBADF, "Bad file descriptor"));
        }
        long base = switch (whence) {
            case SEEK_SET -> 0L;
            case SEEK_CUR -> entry.position;
            case SEEK_END -> filesystem.size(entry.absolutePath);
            default -> Long.MIN_VALUE;
        };
        if (base == Long.MIN_VALUE) {
            return new SeekResult(-1L, FsError.of(HostAbi.EINVAL, "Invalid seek whence"));
        }
        if ((offset > 0 && base > Long.MAX_VALUE - offset)
                || (offset < 0 && base < Long.MIN_VALUE - offset)) {
            return new SeekResult(-1L, FsError.of(HostAbi.EFBIG, "Seek offset out of range"));
        }
        long next = base + offset;
        if (next < 0) {
            return new SeekResult(-1L, FsError.of(HostAbi.EINVAL, "Negative seek position"));
        }
        entry.position = next;
        return new SeekResult(next, null);
    }

    /** Closes one descriptor. @return {@code true} when the descriptor existed. */
    public synchronized boolean close(int fd) {
        return closeResult(fd) == null;
    }

    /** Typed variant of {@link #close(int)}: {@code null} on success or {@code EBADF}. */
    public synchronized FsError closeResult(int fd) {
        if (entries.remove(fd) == null) {
            return FsError.of(HostAbi.EBADF, "Bad file descriptor");
        }
        return null;
    }

    /** Closes every descriptor; called when the outermost run ends or is cancelled. */
    public synchronized void closeAll() {
        entries.clear();
        closed = true;
    }

    /**
     * Closes only descriptors opened by one process token (for example a nested
     * {@code sys_exec} child's {@link RunGuard}) so a crashed child cannot leak descriptors
     * into the parent's shared table.
     *
     * @return how many descriptors were closed
     */
    public synchronized int closeOwnedBy(Object owner) {
        if (owner == null) {
            return 0;
        }
        int before = entries.size();
        entries.entrySet().removeIf(entry -> entry.getValue().owner == owner);
        return before - entries.size();
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized boolean isClosed() {
        return closed;
    }
}
