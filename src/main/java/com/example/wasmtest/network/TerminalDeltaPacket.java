package com.example.wasmtest.network;

import com.example.wasmtest.computer.GpuScreenBuffer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;

import java.util.ArrayList;
import java.util.List;

/**
 * Server -> client: a cell-grid update for a terminal. {@code full} carries every cell (menu
 * open / reconnect / seq resync), otherwise only changed cells are sent. Both variants carry
 * the complete cursor and status metadata and a monotonically increasing {@code seq}.
 */
public record TerminalDeltaPacket(BlockPos pos, long seq, boolean full, boolean powered, boolean busy,
                                   int usedBytes, int capacityBytes, String cwd,
                                   int width, int height, int cursorX, int cursorY, boolean cursorVisible,
                                   List<GpuScreenBuffer.CellChange> cells) {

    private static final int MAX_DIMENSION = 256;
    private static final int MAX_CELLS = 65536;
    private static final int MAX_CWD_CHARS = 200;

    public TerminalDeltaPacket {
        cwd = cwd == null ? "/" : cwd;
        cells = cells == null ? List.of() : List.copyOf(cells);
    }

    public static TerminalDeltaPacket full(BlockPos pos, long seq, boolean powered, boolean busy,
                                            int usedBytes, int capacityBytes, String cwd,
                                            GpuScreenBuffer.Snapshot snapshot) {
        List<GpuScreenBuffer.CellChange> all = new ArrayList<>(snapshot.size());
        for (int i = 0; i < snapshot.size(); i++) {
            all.add(new GpuScreenBuffer.CellChange(i, snapshot.codepoints()[i],
                    snapshot.foregrounds()[i], snapshot.backgrounds()[i]));
        }
        return new TerminalDeltaPacket(pos, seq, true, powered, busy, usedBytes, capacityBytes, cwd,
                snapshot.width(), snapshot.height(), snapshot.cursorX(), snapshot.cursorY(),
                snapshot.cursorVisible(), all);
    }

    public static TerminalDeltaPacket delta(BlockPos pos, long seq, boolean powered, boolean busy,
                                             int usedBytes, int capacityBytes, String cwd,
                                             GpuScreenBuffer.Snapshot previous,
                                             GpuScreenBuffer.Snapshot current) {
        if (previous == null || previous.width() != current.width()
                || previous.height() != current.height()) {
            return full(pos, seq, powered, busy, usedBytes, capacityBytes, cwd, current);
        }
        List<GpuScreenBuffer.CellChange> changes = GpuScreenBuffer.diff(previous, current);
        if (changes == null) {
            return full(pos, seq, powered, busy, usedBytes, capacityBytes, cwd, current);
        }
        return new TerminalDeltaPacket(pos, seq, false, powered, busy, usedBytes, capacityBytes, cwd,
                current.width(), current.height(), current.cursorX(), current.cursorY(),
                current.cursorVisible(), changes);
    }

    public static void encode(TerminalDeltaPacket message, FriendlyByteBuf buffer) {
        buffer.writeBlockPos(message.pos());
        buffer.writeLong(message.seq());
        buffer.writeBoolean(message.full());
        buffer.writeBoolean(message.powered());
        buffer.writeBoolean(message.busy());
        buffer.writeVarInt(Math.max(0, message.usedBytes()));
        buffer.writeVarInt(Math.max(0, message.capacityBytes()));
        String cwd = message.cwd();
        if (cwd.length() > MAX_CWD_CHARS) {
            cwd = cwd.substring(0, MAX_CWD_CHARS);
        }
        buffer.writeUtf(cwd, MAX_CWD_CHARS);
        buffer.writeVarInt(message.width());
        buffer.writeVarInt(message.height());
        buffer.writeVarInt(message.cursorX());
        buffer.writeVarInt(message.cursorY());
        buffer.writeBoolean(message.cursorVisible());
        List<GpuScreenBuffer.CellChange> cells = message.cells();
        buffer.writeVarInt(cells.size());
        if (message.full()) {
            for (GpuScreenBuffer.CellChange cell : cells) {
                buffer.writeVarInt(cell.codepoint());
                buffer.writeInt(cell.foreground());
                buffer.writeInt(cell.background());
            }
        } else {
            for (GpuScreenBuffer.CellChange cell : cells) {
                buffer.writeVarInt(cell.index());
                buffer.writeVarInt(cell.codepoint());
                buffer.writeInt(cell.foreground());
                buffer.writeInt(cell.background());
            }
        }
    }

    public static TerminalDeltaPacket decode(FriendlyByteBuf buffer) {
        BlockPos pos = buffer.readBlockPos();
        long seq = buffer.readLong();
        boolean full = buffer.readBoolean();
        boolean powered = buffer.readBoolean();
        boolean busy = buffer.readBoolean();
        int usedBytes = buffer.readVarInt();
        int capacityBytes = buffer.readVarInt();
        String cwd = buffer.readUtf(MAX_CWD_CHARS);
        int width = buffer.readVarInt();
        int height = buffer.readVarInt();
        int cursorX = buffer.readVarInt();
        int cursorY = buffer.readVarInt();
        boolean cursorVisible = buffer.readBoolean();
        int count = buffer.readVarInt();
        if (width < 0 || height < 0 || width > MAX_DIMENSION || height > MAX_DIMENSION
                || count < 0 || count > MAX_CELLS
                || (long) width * (long) height > MAX_CELLS) {
            throw new IllegalArgumentException("Invalid terminal delta dimensions");
        }
        List<GpuScreenBuffer.CellChange> cells = new ArrayList<>(count);
        if (full) {
            int gridSize = width * height;
            int limit = Math.min(count, gridSize);
            for (int i = 0; i < limit; i++) {
                int codepoint = buffer.readVarInt();
                int foreground = buffer.readInt();
                int background = buffer.readInt();
                cells.add(new GpuScreenBuffer.CellChange(i, codepoint, foreground, background));
            }
            // Consume any extra cells defensively (count is bounded above).
            for (int i = limit; i < count; i++) {
                buffer.readVarInt();
                buffer.readInt();
                buffer.readInt();
            }
        } else {
            for (int i = 0; i < count; i++) {
                int index = buffer.readVarInt();
                int codepoint = buffer.readVarInt();
                int foreground = buffer.readInt();
                int background = buffer.readInt();
                cells.add(new GpuScreenBuffer.CellChange(index, codepoint, foreground, background));
            }
        }
        return new TerminalDeltaPacket(pos, seq, full, powered, busy, usedBytes, capacityBytes,
                cwd, width, height, cursorX, cursorY, cursorVisible, cells);
    }
}
