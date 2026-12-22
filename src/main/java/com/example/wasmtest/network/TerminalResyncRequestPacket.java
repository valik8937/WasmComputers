package com.example.wasmtest.network;

import net.minecraft.network.FriendlyByteBuf;

/** Client -> server: the client missed a delta sequence and asks for a full cell snapshot. */
public record TerminalResyncRequestPacket(int containerId) {
    public static void encode(TerminalResyncRequestPacket message, FriendlyByteBuf buffer) {
        buffer.writeVarInt(message.containerId());
    }

    public static TerminalResyncRequestPacket decode(FriendlyByteBuf buffer) {
        return new TerminalResyncRequestPacket(buffer.readVarInt());
    }
}
