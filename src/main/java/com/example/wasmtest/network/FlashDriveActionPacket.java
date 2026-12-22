package com.example.wasmtest.network;

import net.minecraft.network.FriendlyByteBuf;

/** Client -> server: one file-manager operation on a flash drive opened from the hand. */
public record FlashDriveActionPacket(int containerId, int action, String path, String name, boolean flag) {
    public static final int ACTION_LIST = 0;
    public static final int ACTION_CREATE_DIR = 1;
    public static final int ACTION_DELETE = 2;
    public static final int ACTION_RENAME = 3;
    public static final int ACTION_READ_FILE = 4;

    public static final int MAX_PATH = 200;
    public static final int MAX_NAME = 64;

    public static FlashDriveActionPacket list(int containerId, String path) {
        return new FlashDriveActionPacket(containerId, ACTION_LIST, path, "", false);
    }

    public static FlashDriveActionPacket createDir(int containerId, String parentPath, String name) {
        return new FlashDriveActionPacket(containerId, ACTION_CREATE_DIR, parentPath, name, false);
    }

    public static FlashDriveActionPacket delete(int containerId, String path, boolean recursive) {
        return new FlashDriveActionPacket(containerId, ACTION_DELETE, path, "", recursive);
    }

    public static FlashDriveActionPacket rename(int containerId, String path, String newName) {
        return new FlashDriveActionPacket(containerId, ACTION_RENAME, path, newName, false);
    }

    public static FlashDriveActionPacket readFile(int containerId, String path) {
        return new FlashDriveActionPacket(containerId, ACTION_READ_FILE, path, "", false);
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() > max ? value.substring(0, max) : value;
    }

    public static void encode(FlashDriveActionPacket message, FriendlyByteBuf buffer) {
        buffer.writeVarInt(message.containerId());
        buffer.writeVarInt(message.action());
        buffer.writeUtf(clip(message.path(), MAX_PATH), MAX_PATH);
        buffer.writeUtf(clip(message.name(), MAX_NAME), MAX_NAME);
        buffer.writeBoolean(message.flag());
    }

    public static FlashDriveActionPacket decode(FriendlyByteBuf buffer) {
        return new FlashDriveActionPacket(
                buffer.readVarInt(),
                buffer.readVarInt(),
                buffer.readUtf(MAX_PATH),
                buffer.readUtf(MAX_NAME),
                buffer.readBoolean());
    }
}
