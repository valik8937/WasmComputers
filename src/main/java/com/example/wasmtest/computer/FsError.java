package com.example.wasmtest.computer;

/**
 * Typed filesystem error carrying a stable host errno plus the legacy human readable
 * message. Legacy {@code String}-returning filesystem methods return {@link #message()};
 * Host imports return {@link #code()}. A {@code null} {@code FsError} means success.
 */
public record FsError(int code, String message) {
    public FsError {
        if (code >= 0) {
            throw new IllegalArgumentException("FsError code must be negative: " + code);
        }
        if (message == null) {
            message = "";
        }
    }

    public static FsError of(int code, String message) {
        return new FsError(code, message);
    }

    public boolean isError() {
        return true;
    }

    /** Maps a legacy human readable error string to an errno (best effort fallback). */
    public static FsError fromLegacy(String message) {
        if (message == null) {
            return null;
        }
        int code = switch (message) {
            case "No such file or directory" -> HostAbi.ENOENT;
            case "File exists" -> HostAbi.EEXIST;
            case "Read-only file system" -> HostAbi.EROFS;
            case "Is a directory" -> HostAbi.EISDIR;
            case "Not a directory" -> HostAbi.ENOTDIR;
            case "Directory not empty" -> HostAbi.ENOTEMPTY;
            case "Device or resource busy" -> HostAbi.EBUSY;
            default -> {
                if (message.startsWith("Path too long") || message.startsWith("Path too deep")
                        || message.startsWith("Invalid file name")) {
                    yield HostAbi.ENAMETOOLONG;
                }
                if (message.startsWith("File too large")) {
                    yield HostAbi.EFBIG;
                }
                if (message.startsWith("Disk full") || message.startsWith("Directory full")
                        || message.startsWith("Filesystem full")) {
                    yield HostAbi.ENOSPC;
                }
                yield HostAbi.EINVAL;
            }
        };
        return new FsError(code, message);
    }
}
