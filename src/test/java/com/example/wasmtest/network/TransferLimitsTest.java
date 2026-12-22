package com.example.wasmtest.network;

import com.example.wasmtest.computer.EditorLimits;
import com.example.wasmtest.computer.VirtualFileSystem;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Editor/protocol limits: UTF-8 byte accounting, chunk validation, expiry, rate limiting. */
class TransferLimitsTest {
    @Test
    void utf8LengthCountsBytesNotChars() {
        // Cyrillic is 2 bytes per char, emoji is 4 bytes, ASCII is 1.
        assertEquals(4, EditorLimits.utf8Length("abcd"));
        assertEquals(4, EditorLimits.utf8Length("аб"));
        assertEquals(4, EditorLimits.utf8Length("😀"));
        assertEquals(7, EditorLimits.utf8Length("aб😀"));
        assertTrue(EditorLimits.fitsUtf8("аб", 4));
        assertFalse(EditorLimits.fitsUtf8("аб", 3));
    }

    @Test
    void truncateUtf8NeverSplitsMultiByteCharacters() {
        String text = "a" + "б".repeat(4) + "😀" + "z";
        String truncated = EditorLimits.truncateUtf8(text, 6);
        // "a" + two Cyrillic chars = 5 bytes; a third would need 7.
        assertEquals(5, EditorLimits.utf8Length(truncated));
        assertEquals(text, EditorLimits.truncateUtf8(text, 10_000));

        String emojiCut = EditorLimits.truncateUtf8("ab😀cd", 4);
        assertEquals("ab", emojiCut);
        assertEquals(2, EditorLimits.utf8Length(emojiCut));
    }

    @Test
    void chunkedTransferReassemblesOutOfOrderChunks() throws Exception {
        String payload = "привіт ".repeat(5000); // multi-byte UTF-8, > one chunk
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        List<byte[]> chunks = ChunkedTransfer.split(bytes);
        assertTrue(chunks.size() > 1);
        for (byte[] chunk : chunks) {
            assertTrue(chunk.length <= EditorLimits.CHUNK_BYTES);
        }

        ChunkedTransfer.Assembler assembler = new ChunkedTransfer.Assembler("prog.wat",
                chunks.size(), bytes.length, ChunkedTransfer.Assembler.defaultExpiry(1_000L));
        for (int i = chunks.size() - 1; i >= 0; i--) {
            assembler.accept(i, chunks.size(), bytes.length, chunks.get(i));
        }
        assertTrue(assembler.isComplete());
        assertEquals(payload, assembler.assembleUtf8());
    }

    @Test
    void chunkedTransferRejectsBadMetadataAndOversize() {
        assertThrows(IllegalArgumentException.class,
                () -> ChunkedTransfer.split(new byte[EditorLimits.MAX_BYTES + 1]));
        assertThrows(IllegalArgumentException.class,
                () -> new ChunkedTransfer.Assembler("x", 1, EditorLimits.MAX_BYTES + 1, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> new ChunkedTransfer.Assembler("x", 3, 10, 0L));

        ChunkedTransfer.Assembler assembler = new ChunkedTransfer.Assembler("x", 1, 3, 0L);
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(0, 2, 3, new byte[3]));
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(1, 1, 3, new byte[3]));
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(0, 1, 3, new byte[2]));
        assembler.accept(0, 1, 3, new byte[3]);
        assertThrows(IllegalArgumentException.class,
                () -> assembler.accept(0, 1, 3, new byte[3]));
        assertTrue(assembler.isComplete());
    }

    @Test
    void transferTrackerExpiresAndIsolatesByOwnerAndContainer() {
        TransferTracker tracker = new TransferTracker(16, 4);
        UUID owner = UUID.randomUUID();
        UUID transfer = UUID.randomUUID();
        byte[] payload = "x".repeat(20_000).getBytes(StandardCharsets.UTF_8);
        List<byte[]> chunks = ChunkedTransfer.split(payload);
        assertEquals(2, chunks.size());
        long now = System.currentTimeMillis();

        TransferTracker.Result incomplete = tracker.accept(owner, 7, transfer, "a.wat",
                0, chunks.size(), payload.length, chunks.get(0), now);
        assertFalse(incomplete.complete());

        // The same transfer id under a different container is an isolated transfer.
        TransferTracker.Result otherContainer = tracker.accept(owner, 8, transfer, "a.wat",
                0, chunks.size(), payload.length, chunks.get(0), now);
        assertFalse(otherContainer.complete());
        assertEquals(2, tracker.pendingCount());

        TransferTracker.Result done = tracker.accept(owner, 7, transfer, "a.wat",
                1, chunks.size(), payload.length, chunks.get(1), now);
        assertTrue(done.complete());
        assertEquals(1, tracker.pendingCount());

        // Expired transfers are purged instead of being assembled later.
        tracker.purgeExpired(now + EditorLimits.TRANSFER_TIMEOUT_MILLIS + 1);
        assertEquals(0, tracker.pendingCount());

        tracker.clearOwner(owner);
        assertEquals(0, tracker.pendingCount());
    }

    @Test
    void flashUploadTrackerAllowsFullFlashCapacityAndRejectsOversize() {
        TransferTracker tracker = new TransferTracker(16, 2, VirtualFileSystem.FLASH_CAPACITY);
        UUID owner = UUID.randomUUID();
        UUID transfer = UUID.randomUUID();
        int total = VirtualFileSystem.FLASH_CAPACITY;
        int chunkCount = FlashDriveUploadPacket.chunkCount(total);
        assertEquals(128, chunkCount);
        byte[] payload = new byte[total];
        long now = System.currentTimeMillis();
        TransferTracker.Result result = null;
        for (int i = 0; i < chunkCount; i++) {
            result = tracker.accept(owner, 9, transfer, "0|/big.bin", i, chunkCount, total,
                    FlashDriveUploadPacket.slice(payload, i), now);
            if (i < chunkCount - 1) {
                assertFalse(result.complete());
            }
        }
        assertTrue(result != null && result.complete());
        assertEquals(total, result.assembler().assemble().length);

        // A single byte over the flash capacity is rejected before any buffer is kept.
        byte[] oversize = new byte[VirtualFileSystem.FLASH_CAPACITY + 1];
        assertThrows(IllegalArgumentException.class, () -> tracker.accept(owner, 9, UUID.randomUUID(),
                "0|/too-big.bin", 0, 129, oversize.length, FlashDriveUploadPacket.slice(oversize, 0), now));
        assertEquals(0, tracker.pendingCount());
    }

    @Test
    void rateLimiterRejectsBursts() {
        RateLimiter limiter = new RateLimiter(3, 1.0D);
        long now = System.nanoTime();
        assertTrue(limiter.tryAcquire(1, now));
        assertTrue(limiter.tryAcquire(1, now));
        assertTrue(limiter.tryAcquire(1, now));
        assertFalse(limiter.tryAcquire(1, now));
        // One second later exactly one token has refilled.
        assertTrue(limiter.tryAcquire(1, now + 1_000_000_000L));
        assertFalse(limiter.tryAcquire(1, now + 1_000_000_000L));
    }
}
