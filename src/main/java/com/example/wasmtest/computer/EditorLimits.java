package com.example.wasmtest.computer;

import com.example.wasmtest.i18n.ModLang;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * Shared editor and transfer limits. Everything is measured in UTF-8 bytes so client and
 * server enforce the same bound for ASCII, Cyrillic and emoji text alike.
 */
public final class EditorLimits {
    /** Maximum editable file size in UTF-8 bytes (1 MiB). */
    public static final int MAX_BYTES = 1024 * 1024;
    /** Maximum UTF-8 payload per editor network chunk (16 KiB). */
    public static final int CHUNK_BYTES = 16 * 1024;
    public static final int MAX_CHUNKS = (MAX_BYTES + CHUNK_BYTES - 1) / CHUNK_BYTES;
    public static final int MAX_PATH_CHARS = 200;
    public static final int MAX_NAME_CHARS = 200;
    /** Lifetime of an incomplete chunked transfer on either side (milliseconds). */
    public static final long TRANSFER_TIMEOUT_MILLIS = 30_000L;

    private EditorLimits() {
    }

    public static int utf8Length(String text) {
        return text == null ? 0 : text.getBytes(StandardCharsets.UTF_8).length;
    }

    public static boolean fitsUtf8(String text, int maxBytes) {
        return utf8Length(text) <= maxBytes;
    }

    /**
     * Truncates text to the longest prefix that fits in {@code maxBytes} UTF-8 bytes without
     * splitting a multi-byte character.
     */
    public static String truncateUtf8(String text, int maxBytes) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        if (maxBytes <= 0) {
            return "";
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= maxBytes) {
            return text;
        }
        int end = maxBytes;
        while (end > 0 && (bytes[end] & 0xC0) == 0x80) {
            end--;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    /** Decodes UTF-8 strictly, rejecting malformed byte sequences. */
    public static String decodeStrictUtf8(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes == null ? new byte[0] : bytes))
                .toString();
    }

    /** True when the bytes start with the WebAssembly magic {@code \\0asm}. */
    public static boolean hasWasmMagic(byte[] data) {
        return data != null && data.length >= 4
                && data[0] == 0 && data[1] == 'a' && data[2] == 's' && data[3] == 'm';
    }

    /**
     * True when data must not be treated as editable text: either a WebAssembly binary
     * ({@code \\0asm} magic) or any payload containing a NUL byte. Text files are UTF-8
     * bytes and never contain NUL.
     */
    public static boolean isBinary(byte[] data) {
        if (data == null || data.length == 0) {
            return false;
        }
        if (hasWasmMagic(data)) {
            return true;
        }
        for (byte b : data) {
            if (b == 0) {
                return true;
            }
        }
        return false;
    }

    /** Lowercase hex preview of the first {@code maxBytes} bytes, space separated. */
    public static String hexPreview(byte[] data, int maxBytes) {
        if (data == null || data.length == 0 || maxBytes <= 0) {
            return "";
        }
        StringBuilder out = new StringBuilder();
        int count = Math.min(data.length, maxBytes);
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                out.append(' ');
            }
            out.append(String.format("%02x", data[i]));
        }
        return out.toString();
    }

    /**
     * Localized read-only information shown in the editor instead of binary content, so a
     * save can never overwrite a {@code .wasm} module or other binary file with text.
     */
    public static String binaryInfo(byte[] data) {
        byte[] bytes = data == null ? new byte[0] : data;
        String type = ModLang.tr(hasWasmMagic(bytes)
                ? "editor.wasmtest.binary.wasm_type"
                : "editor.wasmtest.binary.data_type");
        return ModLang.tr("editor.wasmtest.binary.info", type, bytes.length, hexPreview(bytes, 16));
    }
}
