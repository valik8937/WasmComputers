package com.example.wasmtest.client;

import net.minecraft.core.BlockPos;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Client-side cache of the latest terminal snapshot for every computer case. */
public final class ClientTerminalState {
    public record State(boolean powered, boolean busy, int usedBytes, int capacityBytes, String cwd, List<String> lines, long version) {
        public static State initial() {
            return new State(false, false, 0, 0, "/", List.of(), 0L);
        }
    }

    private static final Map<BlockPos, State> STATES = new ConcurrentHashMap<>();
    private static final AtomicLong VERSION = new AtomicLong();

    private ClientTerminalState() {
    }

    public static void update(BlockPos pos, boolean powered, boolean busy, int usedBytes, int capacityBytes,
                              String cwd, List<String> lines) {
        STATES.put(pos, new State(powered, busy, usedBytes, capacityBytes,
                cwd == null || cwd.isEmpty() ? "/" : cwd, List.copyOf(lines), VERSION.incrementAndGet()));
    }

    public static State get(BlockPos pos) {
        return STATES.getOrDefault(pos, State.initial());
    }

    public static void clear() {
        STATES.clear();
    }
}
