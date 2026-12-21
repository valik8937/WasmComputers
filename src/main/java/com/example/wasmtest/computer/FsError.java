package com.example.wasmtest.computer;

/**
 * Typed filesystem error carrying a stable v2 errno plus the legacy human readable
 * message. Legacy {@code String}-returning filesystem methods return {@link #message()};
 * v2 host imports return {@link #code()}. A {@code null} {@code FsError} means success.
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
            case "No such file or directory" -> AbiV2.ENOENT;
            case "File exists" -> AbiV2.EEXIST;
            case "Read-only file system" -> AbiV2.EROFS;
            case "Is a directory" -> AbiV2.EISDIR;
            case "Not a directory" -> AbiV2.ENOTDIR;
            case "Directory not empty" -> AbiV2.ENOTEMPTY;
            case "Device or resource busy" -> AbiV2.EBUSY;
            default -> {
                if (message.startsWith("Path too long") || message.startsWith("Path too deep")
                        || message.startsWith("Invalid file name")) {
                    yield AbiV2.ENAMETOOLONG;
                }
                if (message.startsWith("File too large")) {
                    yield AbiV2.EFBIG;
                }
                if (message.startsWith("Disk full") || message.startsWith("Directory full")
                        || message.startsWith("Filesystem full")) {
                    yield AbiV2.ENOSPC;
                }
                yield AbiV2.EINVAL;
            }
        };
        return new FsError(code, message);
    }
}
