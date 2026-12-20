package com.example.wasmtest.network;

import net.minecraft.network.FriendlyByteBuf;

/** Server -> client: result of saving a program from the editor. */
public record EditorResultPacket(int containerId, boolean ok, String message) {
    public EditorResultPacket(boolean ok, String message) {
        this(-1, ok, message);
    }

    public static void encode(EditorResultPacket message, FriendlyByteBuf buffer) {
        buffer.writeVarInt(message.containerId());
        buffer.writeBoolean(message.ok());
        String text = message.message() == null ? "" : message.message();
        if (text.length() > 1024) {
            text = text.substring(0, 1024);
        }
        buffer.writeUtf(text, 1024);
    }

    public static EditorResultPacket decode(FriendlyByteBuf buffer) {
        return new EditorResultPacket(buffer.readVarInt(), buffer.readBoolean(), buffer.readUtf(1024));
    }
}
