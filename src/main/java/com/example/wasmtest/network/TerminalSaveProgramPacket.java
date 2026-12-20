package com.example.wasmtest.network;

import com.example.wasmtest.computer.EditorLimits;
import net.minecraft.network.FriendlyByteBuf;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Client -> server: one chunk of a program saved from the built-in editor. */
public record TerminalSaveProgramPacket(int containerId, UUID transferId, String name, int chunkIndex,
                                         int chunkCount, int totalBytes, byte[] chunk) {
    public static final int MAX_NAME = EditorLimits.MAX_NAME_CHARS;
    public static final int MAX_CHUNK_BYTES = EditorLimits.CHUNK_BYTES;
    public static final int MAX_TOTAL_BYTES = EditorLimits.MAX_BYTES;

    /** Splits editor code into bounded UTF-8 chunks for one transfer. */
    public static List<TerminalSaveProgramPacket> split(int containerId, UUID transferId, String name, String code) {
        String safeName = sanitizeName(name);
        byte[] bytes = (code == null ? "" : code).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_TOTAL_BYTES) {
            throw new IllegalArgumentException("Editor content exceeds " + MAX_TOTAL_BYTES + " bytes");
        }
        List<byte[]> chunks = ChunkedTransfer.split(bytes);
        List<TerminalSaveProgramPacket> packets = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            packets.add(new TerminalSaveProgramPacket(containerId, transferId, safeName, i,
                    chunks.size(), bytes.length, chunks.get(i)));
        }
        return packets;
    }

    public static String sanitizeName(String name) {
        String value = name == null ? "" : name;
        return value.length() > MAX_NAME ? value.substring(0, MAX_NAME) : value;
    }

    public static void encode(TerminalSaveProgramPacket message, FriendlyByteBuf buffer) {
        buffer.writeVarInt(message.containerId());
        buffer.writeUUID(message.transferId() == null ? new UUID(0L, 0L) : message.transferId());
        buffer.writeUtf(sanitizeName(message.name()), MAX_NAME);
        buffer.writeVarInt(message.chunkIndex());
        buffer.writeVarInt(message.chunkCount());
        buffer.writeVarInt(message.totalBytes());
        byte[] data = message.chunk() == null ? new byte[0] : message.chunk();
        if (data.length > MAX_CHUNK_BYTES) {
            throw new IllegalArgumentException("Editor chunk exceeds " + MAX_CHUNK_BYTES + " bytes");
        }
        buffer.writeByteArray(data);
    }

    public static TerminalSaveProgramPacket decode(FriendlyByteBuf buffer) {
        int containerId = buffer.readVarInt();
        UUID transferId = buffer.readUUID();
        String name = buffer.readUtf(MAX_NAME);
        int chunkIndex = buffer.readVarInt();
        int chunkCount = buffer.readVarInt();
        int totalBytes = buffer.readVarInt();
        byte[] chunk = buffer.readByteArray(MAX_CHUNK_BYTES);
        return new TerminalSaveProgramPacket(containerId, transferId, name, chunkIndex, chunkCount, totalBytes, chunk);
    }
}
