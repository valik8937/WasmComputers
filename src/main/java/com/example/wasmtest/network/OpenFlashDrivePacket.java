package com.example.wasmtest.network;

import net.minecraft.network.FriendlyByteBuf;

/** Client -> server: open the flash-drive file manager for a drive installed in a computer slot. */
public record OpenFlashDrivePacket(int containerId, int slot) {
    public static void encode(OpenFlashDrivePacket message, FriendlyByteBuf buffer) {
        buffer.writeVarInt(message.containerId());
        buffer.writeVarInt(message.slot());
    }

    public static OpenFlashDrivePacket decode(FriendlyByteBuf buffer) {
        return new OpenFlashDrivePacket(buffer.readVarInt(), buffer.readVarInt());
    }
}
