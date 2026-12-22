package com.example.wasmtest.network;

import com.example.wasmtest.computer.EditorLimits;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Bounded, expiring manager for in-flight chunked editor transfers. Keys include the
 * transfer owner, container id and transfer id so two computers or two editor sessions can
 * never mix chunks. Invalid chunks drop the partial transfer.
 */
public final class TransferTracker {
    public record Key(UUID owner, int containerId, UUID transferId) {
    }

    public record Result(boolean complete, String label, ChunkedTransfer.Assembler assembler) {
    }

    private record Entry(String label, ChunkedTransfer.Assembler assembler) {
    }

    private final int maxPending;
    private final int maxPerOwner;
    private final int maxBytes;
    private final Map<Key, Entry> pending = new LinkedHashMap<>();

    public TransferTracker(int maxPending, int maxPerOwner) {
        this(maxPending, maxPerOwner, EditorLimits.MAX_BYTES);
    }

    public TransferTracker(int maxPending, int maxPerOwner, int maxBytes) {
        if (maxPending < 1 || maxPerOwner < 1 || maxBytes <= 0) {
            throw new IllegalArgumentException("Transfer limits must be positive");
        }
        this.maxPending = maxPending;
        this.maxPerOwner = maxPerOwner;
        this.maxBytes = maxBytes;
    }

    public synchronized Result accept(UUID owner, int containerId, UUID transferId, String label,
                                      int chunkIndex, int chunkCount, int totalBytes, byte[] chunk, long nowMillis) {
        if (transferId == null) {
            throw new IllegalArgumentException("Missing transfer id");
        }
        purgeExpired(nowMillis);
        Key key = new Key(owner, containerId, transferId);
        Entry entry = pending.get(key);
        if (entry == null) {
            if (pending.size() >= maxPending) {
                throw new IllegalStateException("Too many pending transfers");
            }
            if (owner != null) {
                int owned = 0;
                for (Key existing : pending.keySet()) {
                    if (Objects.equals(existing.owner(), owner)) {
                        owned++;
                    }
                }
                if (owned >= maxPerOwner) {
                    throw new IllegalStateException("Too many pending transfers for player");
                }
            }
            ChunkedTransfer.Assembler assembler = new ChunkedTransfer.Assembler(label,
                    chunkCount, totalBytes, ChunkedTransfer.Assembler.defaultExpiry(nowMillis), maxBytes);
            entry = new Entry(label, assembler);
            pending.put(key, entry);
        } else {
            if (entry.assembler().isExpired(nowMillis)) {
                pending.remove(key);
                throw new IllegalArgumentException("Transfer expired");
            }
            if (!Objects.equals(entry.label(), label)) {
                pending.remove(key);
                throw new IllegalArgumentException("Transfer metadata changed");
            }
        }
        try {
            entry.assembler().accept(chunkIndex, chunkCount, totalBytes, chunk);
        } catch (IllegalArgumentException e) {
            pending.remove(key);
            throw e;
        }
        if (entry.assembler().isComplete()) {
            pending.remove(key);
            return new Result(true, entry.label(), entry.assembler());
        }
        return new Result(false, entry.label(), entry.assembler());
    }

    public synchronized void purgeExpired(long nowMillis) {
        pending.entrySet().removeIf(entry -> entry.getValue().assembler().isExpired(nowMillis));
    }

    public synchronized void clearOwner(UUID owner) {
        pending.keySet().removeIf(key -> Objects.equals(key.owner(), owner));
    }

    public synchronized void clear() {
        pending.clear();
    }

    public synchronized int pendingCount() {
        return pending.size();
    }

    public synchronized List<UUID> pendingTransferIds() {
        List<UUID> ids = new ArrayList<>();
        for (Key key : pending.keySet()) {
            ids.add(key.transferId());
        }
        return ids;
    }
}
