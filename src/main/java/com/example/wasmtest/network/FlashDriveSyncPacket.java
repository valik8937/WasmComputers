package com.example.wasmtest.network;

import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Server -> client: current directory listing and status of an open flash drive menu.
 * Upload completions also carry the transfer id and whether the sync is an upload result,
 * so the client can match responses to its paced upload queue.
 */
public record FlashDriveSyncPacket(int containerId, String path, List<Entry> entries, int usedBytes,
                                   int capacityBytes, boolean ok, String message, String savedPath,
                                   boolean uploadResult, UUID transferId) {
    public static final int MAX_PATH = 200;
    public static final int MAX_NAME = 32;
    public static final int MAX_ENTRIES = 512;
    public static final int MAX_MESSAGE = 1024;

    public record Entry(String name, boolean directory, int size) {
    }

    public FlashDriveSyncPacket {
        path = path == null || path.isEmpty() ? "/" : clip(path, MAX_PATH);
        entries = entries == null ? List.of() : List.copyOf(entries);
        message = message == null ? "" : clip(message, MAX_MESSAGE);
        savedPath = savedPath == null ? "" : clip(savedPath, MAX_PATH);
    }

    public FlashDriveSyncPacket(int containerId, String path, List<Entry> entries, int usedBytes,
                                int capacityBytes, boolean ok, String message, String savedPath) {
        this(containerId, path, entries, usedBytes, capacityBytes, ok, message, savedPath, false, null);
    }

    public FlashDriveSyncPacket(int containerId, String path, List<Entry> entries, int usedBytes,
                                int capacityBytes, boolean ok, String message) {
        this(containerId, path, entries, usedBytes, capacityBytes, ok, message, "", false, null);
    }

    private static String clip(String value, int max) {
        return value.length() > max ? value.substring(0, max) : value;
    }

    public static void encode(FlashDriveSyncPacket message, FriendlyByteBuf buffer) {
        buffer.writeVarInt(message.containerId());
        buffer.writeUtf(clip(message.path(), MAX_PATH), MAX_PATH);
        List<Entry> entries = message.entries();
        buffer.writeVarInt(entries.size());
        for (Entry entry : entries) {
            String name = entry.name() == null ? "" : clip(entry.name(), MAX_NAME);
            buffer.writeUtf(name, MAX_NAME);
            buffer.writeBoolean(entry.directory());
            buffer.writeVarInt(Math.max(0, entry.size()));
        }
        buffer.writeVarInt(Math.max(0, message.usedBytes()));
        buffer.writeVarInt(Math.max(0, message.capacityBytes()));
        buffer.writeBoolean(message.ok());
        buffer.writeUtf(clip(message.message(), MAX_MESSAGE), MAX_MESSAGE);
        buffer.writeUtf(clip(message.savedPath(), MAX_PATH), MAX_PATH);
        buffer.writeBoolean(message.uploadResult());
        buffer.writeBoolean(message.transferId() != null);
        if (message.transferId() != null) {
            buffer.writeUUID(message.transferId());
        }
    }

    public static FlashDriveSyncPacket decode(FriendlyByteBuf buffer) {
        int containerId = buffer.readVarInt();
        String path = buffer.readUtf(MAX_PATH);
        int count = Math.min(buffer.readVarInt(), MAX_ENTRIES);
        List<Entry> entries = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String name = buffer.readUtf(MAX_NAME);
            boolean directory = buffer.readBoolean();
            int size = buffer.readVarInt();
            entries.add(new Entry(name, directory, size));
        }
        int used = buffer.readVarInt();
        int capacity = buffer.readVarInt();
        boolean ok = buffer.readBoolean();
        String message = buffer.readUtf(MAX_MESSAGE);
        String savedPath = buffer.readUtf(MAX_PATH);
        boolean uploadResult = buffer.readBoolean();
        UUID transferId = buffer.readBoolean() ? buffer.readUUID() : null;
        return new FlashDriveSyncPacket(containerId, path, entries, used, capacity, ok, message,
                savedPath, uploadResult, transferId);
    }
}
