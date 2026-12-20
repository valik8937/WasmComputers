package com.example.wasmtest.network;

import net.minecraft.network.FriendlyByteBuf;

/** Client -> server: a line submitted in the terminal. */
public record TerminalInputPacket(int containerId, String line) {
    public static void encode(TerminalInputPacket message, FriendlyByteBuf buffer) {
        buffer.writeVarInt(message.containerId());
        String line = message.line() == null ? "" : message.line();
        if (line.length() > 512) {
            line = line.substring(0, 512);
        }
        buffer.writeUtf(line, 512);
    }

    public static TerminalInputPacket decode(FriendlyByteBuf buffer) {
        return new TerminalInputPacket(buffer.readVarInt(), buffer.readUtf(512));
    }
}
