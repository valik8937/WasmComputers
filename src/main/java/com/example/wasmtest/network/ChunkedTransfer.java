package com.example.wasmtest.network;

import com.example.wasmtest.computer.EditorLimits;
import com.example.wasmtest.i18n.ModLang;

import java.nio.charset.CharacterCodingException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Chunked UTF-8 transfer helpers for editor traffic. Each transfer is identified by a
 * UUID and consists of bounded chunks with consistent count/total metadata and an expiry.
 */
public final class ChunkedTransfer {
    private ChunkedTransfer() {
    }

    /** Splits a byte payload into chunks of at most {@link EditorLimits#CHUNK_BYTES}. */
    public static List<byte[]> split(byte[] payload) {
        return split(payload, EditorLimits.MAX_BYTES);
    }

    /** Splits a byte payload into chunks, enforcing a custom maximum payload size. */
    public static List<byte[]> split(byte[] payload, int maxBytes) {
        byte[] data = payload == null ? new byte[0] : payload;
        if (maxBytes <= 0 || data.length > maxBytes) {
            throw new IllegalArgumentException("Transfer payload exceeds " + maxBytes + " bytes");
        }
        int chunkCount = Math.max(1, (data.length + EditorLimits.CHUNK_BYTES - 1) / EditorLimits.CHUNK_BYTES);
        if (chunkCount > maxChunks(maxBytes)) {
            throw new IllegalArgumentException("Transfer payload exceeds " + maxBytes + " bytes");
        }
        List<byte[]> chunks = new ArrayList<>(chunkCount);
        for (int index = 0; index < chunkCount; index++) {
            int start = index * EditorLimits.CHUNK_BYTES;
            int end = Math.min(data.length, start + EditorLimits.CHUNK_BYTES);
            chunks.add(Arrays.copyOfRange(data, start, end));
        }
        return chunks;
    }

    private static int maxChunks(int maxBytes) {
        return Math.max(1, (maxBytes + EditorLimits.CHUNK_BYTES - 1) / EditorLimits.CHUNK_BYTES);
    }

    /**
     * Reassembles a single chunked transfer, validating every chunk size, index, total and
     * expiry so malformed or oversized packets cannot allocate arbitrary buffers.
     */
    public static final class Assembler {
        private final String label;
        private final int chunkCount;
        private final int totalBytes;
        private final long expiresAtMillis;
        private final byte[][] chunks;
        private int receivedChunks;
        private int receivedBytes;

        public Assembler(String label, int chunkCount, int totalBytes, long expiresAtMillis) {
            this(label, chunkCount, totalBytes, expiresAtMillis, EditorLimits.MAX_BYTES);
        }

        public Assembler(String label, int chunkCount, int totalBytes, long expiresAtMillis, int maxBytes) {
            validateHeader(chunkCount, totalBytes, maxBytes);
            this.label = label == null ? "" : label;
            this.chunkCount = chunkCount;
            this.totalBytes = totalBytes;
            this.expiresAtMillis = expiresAtMillis;
            this.chunks = new byte[chunkCount][];
        }

        public static long defaultExpiry(long nowMillis) {
            return nowMillis + EditorLimits.TRANSFER_TIMEOUT_MILLIS;
        }

        public String label() {
            return label;
        }

        public int chunkCount() {
            return chunkCount;
        }

        public int totalBytes() {
            return totalBytes;
        }

        public long expiresAtMillis() {
            return expiresAtMillis;
        }

        public boolean isExpired(long nowMillis) {
            return nowMillis > expiresAtMillis;
        }

        public static void validateHeader(int chunkCount, int totalBytes) {
            validateHeader(chunkCount, totalBytes, EditorLimits.MAX_BYTES);
        }

        public static void validateHeader(int chunkCount, int totalBytes, int maxBytes) {
            if (maxBytes <= 0 || totalBytes < 0 || totalBytes > maxBytes) {
                throw new IllegalArgumentException("Invalid transfer size " + totalBytes);
            }
            int expectedChunks = Math.max(1,
                    (totalBytes + EditorLimits.CHUNK_BYTES - 1) / EditorLimits.CHUNK_BYTES);
            if (chunkCount != expectedChunks || chunkCount < 1 || chunkCount > maxChunks(maxBytes)) {
                throw new IllegalArgumentException("Invalid transfer chunk count " + chunkCount);
            }
        }

        public synchronized void accept(int chunkIndex, int packetChunkCount, int packetTotalBytes, byte[] data) {
            if (packetChunkCount != chunkCount || packetTotalBytes != totalBytes) {
                throw new IllegalArgumentException("Inconsistent editor transfer metadata");
            }
            if (chunkIndex < 0 || chunkIndex >= chunkCount) {
                throw new IllegalArgumentException("Invalid editor chunk index " + chunkIndex);
            }
            if (chunks[chunkIndex] != null) {
                throw new IllegalArgumentException("Duplicate editor chunk " + chunkIndex);
            }
            byte[] bytes = data == null ? new byte[0] : data;
            int expectedLength = expectedChunkLength(chunkIndex);
            if (bytes.length != expectedLength) {
                throw new IllegalArgumentException("Invalid editor chunk length " + bytes.length
                        + " (expected " + expectedLength + ")");
            }
            chunks[chunkIndex] = bytes.clone();
            receivedChunks++;
            receivedBytes += bytes.length;
            if (receivedChunks > chunkCount || receivedBytes > totalBytes) {
                throw new IllegalArgumentException("Editor transfer exceeds declared bounds");
            }
        }

        private int expectedChunkLength(int index) {
            int start = index * EditorLimits.CHUNK_BYTES;
            return Math.min(EditorLimits.CHUNK_BYTES, totalBytes - start);
        }

        public synchronized boolean isComplete() {
            return receivedChunks == chunkCount;
        }

        public synchronized byte[] assemble() {
            if (!isComplete()) {
                throw new IllegalStateException("Editor transfer is incomplete");
            }
            byte[] result = new byte[totalBytes];
            int offset = 0;
            for (byte[] chunk : chunks) {
                System.arraycopy(chunk, 0, result, offset, chunk.length);
                offset += chunk.length;
            }
            if (offset != totalBytes) {
                throw new IllegalStateException("Editor transfer size mismatch");
            }
            return result;
        }

        public String assembleUtf8() throws CharacterCodingException {
            return EditorLimits.decodeStrictUtf8(assemble());
        }
    }
}
