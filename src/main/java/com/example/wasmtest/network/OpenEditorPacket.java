package com.example.wasmtest.network;

import com.example.wasmtest.computer.EditorLimits;
import net.minecraft.network.FriendlyByteBuf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Server -> client: one chunk of a file opened in the built-in editor. */
public record OpenEditorPacket(int containerId, UUID transferId, String path, int chunkIndex,
                               int chunkCount, int totalBytes, byte[] chunk, boolean readOnly) {
    public static final int MAX_PATH = EditorLimits.MAX_PATH_CHARS;
    public static final int MAX_CHUNK_BYTES = EditorLimits.CHUNK_BYTES;
    public static final int MAX_TOTAL_BYTES = EditorLimits.MAX_BYTES;

    /** Splits editor content into bounded UTF-8 chunks for one transfer. */
    public static List<OpenEditorPacket> split(int containerId, UUID transferId, String path, String content) {
        return split(containerId, transferId, path, content, false);
    }

    /** Splits editor content into bounded UTF-8 chunks; {@code readOnly} marks binary files. */
    public static List<OpenEditorPacket> split(int containerId, UUID transferId, String path, String content,
                                               boolean readOnly) {
        String safePath = sanitizePath(path);
        byte[] bytes = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_TOTAL_BYTES) {
            throw new IllegalArgumentException("Editor content exceeds " + MAX_TOTAL_BYTES + " bytes");
        }
        List<byte[]> chunks = ChunkedTransfer.split(bytes);
        List<OpenEditorPacket> packets = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            packets.add(new OpenEditorPacket(containerId, transferId, safePath, i, chunks.size(), bytes.length, chunks.get(i), readOnly));
        }
        return packets;
    }

    public static String sanitizePath(String path) {
        String value = path == null || path.isEmpty() ? "main.wat" : path;
        return value.length() > MAX_PATH ? value.substring(0, MAX_PATH) : value;
    }

    public static void encode(OpenEditorPacket message, FriendlyByteBuf buffer) {
        buffer.writeVarInt(message.containerId());
        buffer.writeUUID(message.transferId() == null ? new UUID(0L, 0L) : message.transferId());
        buffer.writeUtf(sanitizePath(message.path()), MAX_PATH);
        buffer.writeVarInt(message.chunkIndex());
        buffer.writeVarInt(message.chunkCount());
        buffer.writeVarInt(message.totalBytes());
        byte[] data = message.chunk() == null ? new byte[0] : message.chunk();
        if (data.length > MAX_CHUNK_BYTES) {
            throw new IllegalArgumentException("Editor chunk exceeds " + MAX_CHUNK_BYTES + " bytes");
        }
        buffer.writeByteArray(data);
        buffer.writeBoolean(message.readOnly());
    }

    public static OpenEditorPacket decode(FriendlyByteBuf buffer) {
        int containerId = buffer.readVarInt();
        UUID transferId = buffer.readUUID();
        String path = buffer.readUtf(MAX_PATH);
        int chunkIndex = buffer.readVarInt();
        int chunkCount = buffer.readVarInt();
        int totalBytes = buffer.readVarInt();
        byte[] chunk = buffer.readByteArray(MAX_CHUNK_BYTES);
        boolean readOnly = buffer.readBoolean();
        return new OpenEditorPacket(containerId, transferId, path, chunkIndex, chunkCount, totalBytes, chunk, readOnly);
    }
}
