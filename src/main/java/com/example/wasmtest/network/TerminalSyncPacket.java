package com.example.wasmtest.network;

import com.example.wasmtest.computer.TerminalBuffer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;

/** Server -> client: full terminal state of a computer case. */
public record TerminalSyncPacket(BlockPos pos, boolean powered, boolean busy, int usedBytes, int capacityBytes,
                                 String cwd, List<String> lines) {
    public static void encode(TerminalSyncPacket message, FriendlyByteBuf buffer) {
        buffer.writeBlockPos(message.pos());
        buffer.writeBoolean(message.powered());
        buffer.writeBoolean(message.busy());
        buffer.writeVarInt(message.usedBytes());
        buffer.writeVarInt(message.capacityBytes());
        String cwd = message.cwd() == null ? "/" : message.cwd();
        if (cwd.length() > 200) {
            cwd = cwd.substring(0, 200);
        }
        buffer.writeUtf(cwd, 200);
        List<String> lines = message.lines();
        buffer.writeVarInt(lines.size());
        for (String line : lines) {
            String safe = line == null ? "" : line;
            if (safe.length() > TerminalBuffer.MAX_LINE_LENGTH) {
                safe = safe.substring(0, TerminalBuffer.MAX_LINE_LENGTH);
            }
            buffer.writeUtf(safe, TerminalBuffer.MAX_LINE_LENGTH);
        }
    }

    public static TerminalSyncPacket decode(FriendlyByteBuf buffer) {
        BlockPos pos = buffer.readBlockPos();
        boolean powered = buffer.readBoolean();
        boolean busy = buffer.readBoolean();
        int used = buffer.readVarInt();
        int capacity = buffer.readVarInt();
        String cwd = buffer.readUtf(200);
        int count = Math.min(buffer.readVarInt(), 300);
        List<String> lines = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            lines.add(buffer.readUtf(TerminalBuffer.MAX_LINE_LENGTH));
        }
        return new TerminalSyncPacket(pos, powered, busy, used, capacity, cwd, List.copyOf(lines));
    }
}
