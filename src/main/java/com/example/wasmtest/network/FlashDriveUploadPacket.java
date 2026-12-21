package com.example.wasmtest.network;

import com.example.wasmtest.computer.EditorLimits;
import com.example.wasmtest.computer.VirtualFileSystem;
import net.minecraft.network.FriendlyByteBuf;

import java.util.UUID;

/** Client -> server: one chunk of a file being written or uploaded onto a flash drive. */
public record FlashDriveUploadPacket(int containerId, UUID transferId, String path, boolean overwrite,
                                     int chunkIndex, int chunkCount, int totalBytes, byte[] chunk) {
    public static final int MAX_PATH = 200;
    public static final int MAX_CHUNK_BYTES = EditorLimits.CHUNK_BYTES;
    public static final int MAX_TOTAL_BYTES = VirtualFileSystem.FLASH_CAPACITY;

    public static int chunkCount(int totalBytes) {
        if (totalBytes < 0 || totalBytes > MAX_TOTAL_BYTES) {
            throw new IllegalArgumentException("Upload exceeds " + MAX_TOTAL_BYTES + " bytes");
        }
        return Math.max(1, (totalBytes + MAX_CHUNK_BYTES - 1) / MAX_CHUNK_BYTES);
    }

    public static byte[] slice(byte[] data, int chunkIndex) {
        byte[] bytes = data == null ? new byte[0] : data;
        int start = chunkIndex * MAX_CHUNK_BYTES;
        if (chunkIndex < 0 || start >= Math.max(1, bytes.length)) {
            if (chunkIndex == 0 && bytes.length == 0) {
                return new byte[0];
            }
            throw new IllegalArgumentException("Invalid upload chunk index " + chunkIndex);
        }
        int end = Math.min(bytes.length, start + MAX_CHUNK_BYTES);
        return java.util.Arrays.copyOfRange(bytes, start, end);
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    public static void encode(FlashDriveUploadPacket message, FriendlyByteBuf buffer) {
        buffer.writeVarInt(message.containerId());
        buffer.writeUUID(message.transferId() == null ? new UUID(0L, 0L) : message.transferId());
        buffer.writeUtf(clip(message.path(), MAX_PATH), MAX_PATH);
        buffer.writeBoolean(message.overwrite());
        buffer.writeVarInt(message.chunkIndex());
        buffer.writeVarInt(message.chunkCount());
        buffer.writeVarInt(message.totalBytes());
        byte[] data = message.chunk() == null ? new byte[0] : message.chunk();
        if (data.length > MAX_CHUNK_BYTES) {
            throw new IllegalArgumentException("Upload chunk exceeds " + MAX_CHUNK_BYTES + " bytes");
        }
        buffer.writeByteArray(data);
    }

    public static FlashDriveUploadPacket decode(FriendlyByteBuf buffer) {
        return new FlashDriveUploadPacket(
                buffer.readVarInt(),
                buffer.readUUID(),
                buffer.readUtf(MAX_PATH),
                buffer.readBoolean(),
                buffer.readVarInt(),
                buffer.readVarInt(),
                buffer.readVarInt(),
                buffer.readByteArray(MAX_CHUNK_BYTES));
    }
}
