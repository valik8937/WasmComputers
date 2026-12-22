package com.example.wasmtest.client;

import com.example.wasmtest.computer.GpuScreenBuffer;
import com.example.wasmtest.network.TerminalDeltaPacket;
import net.minecraft.core.BlockPos;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Client-side cache of the latest cell-grid screen for every computer case. */
public final class ClientTerminalState {
    public enum ApplyResult {
        APPLIED,
        NEEDS_RESYNC
    }

    /** Mutable client copy of the server's W x H cell matrix. Only touched on the client thread. */
    public static final class State {
        private boolean powered;
        private boolean busy;
        private int usedBytes;
        private int capacityBytes;
        private String cwd = "/";
        private int width;
        private int height;
        private int[] codepoints = new int[0];
        private int[] foregrounds = new int[0];
        private int[] backgrounds = new int[0];
        private int cursorX;
        private int cursorY;
        private boolean cursorVisible;
        private long seq = -1L;
        private long version;

        public boolean powered() {
            return powered;
        }

        public boolean busy() {
            return busy;
        }

        public int usedBytes() {
            return usedBytes;
        }

        public int capacityBytes() {
            return capacityBytes;
        }

        public String cwd() {
            return cwd;
        }

        public int width() {
            return width;
        }

        public int height() {
            return height;
        }

        public int cursorX() {
            return cursorX;
        }

        public int cursorY() {
            return cursorY;
        }

        public boolean cursorVisible() {
            return cursorVisible;
        }

        public long seq() {
            return seq;
        }

        public long version() {
            return version;
        }

        public int codepointAt(int x, int y) {
            if (x < 0 || y < 0 || x >= width || y >= height) {
                return GpuScreenBuffer.SPACE;
            }
            return codepoints[y * width + x];
        }

        public int foregroundAt(int x, int y) {
            if (x < 0 || y < 0 || x >= width || y >= height) {
                return GpuScreenBuffer.DEFAULT_FG;
            }
            return foregrounds[y * width + x];
        }

        public int backgroundAt(int x, int y) {
            if (x < 0 || y < 0 || x >= width || y >= height) {
                return GpuScreenBuffer.DEFAULT_BG;
            }
            return backgrounds[y * width + x];
        }

        private void applyMetadata(TerminalDeltaPacket message) {
            powered = message.powered();
            busy = message.busy();
            usedBytes = message.usedBytes();
            capacityBytes = message.capacityBytes();
            cwd = message.cwd() == null || message.cwd().isEmpty() ? "/" : message.cwd();
            cursorX = message.cursorX();
            cursorY = message.cursorY();
            cursorVisible = message.cursorVisible();
            seq = message.seq();
            version = VERSION.incrementAndGet();
        }
    }

    private static final Map<BlockPos, State> STATES = new ConcurrentHashMap<>();
    private static final AtomicLong VERSION = new AtomicLong();

    private ClientTerminalState() {
    }

    public static State get(BlockPos pos) {
        return STATES.computeIfAbsent(pos, ignored -> new State());
    }

    public static ApplyResult apply(TerminalDeltaPacket message) {
        State state = get(message.pos());
        synchronized (state) {
            if (message.full()) {
                int width = Math.max(0, message.width());
                int height = Math.max(0, message.height());
                int size = width * height;
                int[] codepoints = new int[size];
                int[] foregrounds = new int[size];
                int[] backgrounds = new int[size];
                java.util.Arrays.fill(codepoints, GpuScreenBuffer.SPACE);
                java.util.Arrays.fill(foregrounds, GpuScreenBuffer.DEFAULT_FG);
                java.util.Arrays.fill(backgrounds, GpuScreenBuffer.DEFAULT_BG);
                for (GpuScreenBuffer.CellChange cell : message.cells()) {
                    int index = cell.index();
                    if (index < 0 || index >= size) {
                        continue;
                    }
                    codepoints[index] = cell.codepoint();
                    foregrounds[index] = cell.foreground();
                    backgrounds[index] = cell.background();
                }
                state.width = width;
                state.height = height;
                state.codepoints = codepoints;
                state.foregrounds = foregrounds;
                state.backgrounds = backgrounds;
                state.applyMetadata(message);
                return ApplyResult.APPLIED;
            }
            if (state.width != message.width() || state.height != message.height()
                    || state.seq < 0 || message.seq() != state.seq + 1) {
                return ApplyResult.NEEDS_RESYNC;
            }
            int size = state.width * state.height;
            for (GpuScreenBuffer.CellChange cell : message.cells()) {
                int index = cell.index();
                if (index < 0 || index >= size) {
                    continue;
                }
                state.codepoints[index] = cell.codepoint();
                state.foregrounds[index] = cell.foreground();
                state.backgrounds[index] = cell.background();
            }
            state.applyMetadata(message);
            return ApplyResult.APPLIED;
        }
    }

    public static void clear() {
        STATES.clear();
    }
}
