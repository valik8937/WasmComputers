package com.example.wasmtest.computer;

import com.example.wasmtest.network.FlashDriveUploadPacket;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** File-manager support on the virtual filesystem: rename, sanitising and upload chunking. */
class FlashDriveManagerTest {
    @Test
    void renameMovesFilesAndDirectoriesInPlace() {
        VirtualFileSystem fs = new VirtualFileSystem(VirtualFileSystem.FLASH_CAPACITY);
        assertNull(fs.writeFile("/notes.txt", "hello".getBytes(StandardCharsets.UTF_8)));
        assertNull(fs.mkdir("/docs", false));
        assertNull(fs.writeFile("/docs/a.txt", "a".getBytes(StandardCharsets.UTF_8)));

        assertNull(fs.rename("/notes.txt", "readme.txt"));
        assertFalse(fs.exists("/notes.txt"));
        assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8), fs.readFile("/readme.txt"));

        assertNull(fs.rename("/docs", "archive"));
        assertFalse(fs.isDirectory("/docs"));
        assertTrue(fs.isDirectory("/archive"));
        assertTrue(fs.isFile("/archive/a.txt"));
    }

    @Test
    void renameRejectsCollisionsRootInvalidNamesAndMissingEntries() {
        VirtualFileSystem fs = new VirtualFileSystem(VirtualFileSystem.FLASH_CAPACITY);
        assertNull(fs.writeFile("/a.txt", new byte[]{1}));
        assertNull(fs.writeFile("/b.txt", new byte[]{2}));

        assertEquals("File exists", fs.rename("/a.txt", "b.txt"));
        assertEquals("Cannot rename root directory", fs.rename("/", "root"));
        assertTrue(fs.rename("/a.txt", "bad name").startsWith("Invalid file name"));
        assertEquals("No such file or directory", fs.rename("/missing.txt", "other.txt"));
        // Renaming a missing entry to its own basename must still fail instead of reporting success.
        assertEquals("No such file or directory", fs.rename("/missing.txt", "missing.txt"));
        assertNull(fs.rename("/a.txt", "a.txt"));
    }

    @Test
    void sanitizeNameProducesValidDriveNames() {
        assertEquals("my_file.txt", VirtualFileSystem.sanitizeName("my file.txt"));
        assertEquals("report_2026_.txt", VirtualFileSystem.sanitizeName("report:2026?.txt"));
        assertEquals("file", VirtualFileSystem.sanitizeName(""));
        assertEquals("file", VirtualFileSystem.sanitizeName(".."));
        assertEquals("prog.wasm", VirtualFileSystem.sanitizeName("prog.wasm"));

        String longName = "a".repeat(60) + ".wasm";
        String sanitized = VirtualFileSystem.sanitizeName(longName);
        assertTrue(VirtualFileSystem.isValidName(sanitized), sanitized);
        assertTrue(sanitized.endsWith(".wasm"), sanitized);
        assertEquals(VirtualFileSystem.MAX_NAME_LENGTH, sanitized.length());
    }

    @Test
    void normalizeAndChildPathHelpers() {
        assertEquals("/", VirtualFileSystem.normalizePath(null));
        assertEquals("/a/c", VirtualFileSystem.normalizePath("/a/./b/../c/"));
        assertEquals("/b", VirtualFileSystem.normalizePath("../../b"));
        assertEquals("/root.txt", VirtualFileSystem.childPath("/", "root.txt"));
        assertEquals("/dir/file.txt", VirtualFileSystem.childPath("/dir", "file.txt"));
        assertEquals("/dir", VirtualFileSystem.dirname("/dir/file.txt"));
        assertEquals("/", VirtualFileSystem.dirname("/file.txt"));
        assertEquals("file.txt", VirtualFileSystem.basename("/dir/file.txt"));
    }

    @Test
    void uploadPacketChunkingCoversEmptyExactAndMultiChunkFiles() {
        assertEquals(1, FlashDriveUploadPacket.chunkCount(0));
        assertEquals(1, FlashDriveUploadPacket.chunkCount(EditorLimits.CHUNK_BYTES));
        assertEquals(2, FlashDriveUploadPacket.chunkCount(EditorLimits.CHUNK_BYTES + 1));
        assertEquals(128, FlashDriveUploadPacket.chunkCount(VirtualFileSystem.FLASH_CAPACITY));

        assertArrayEquals(new byte[0], FlashDriveUploadPacket.slice(new byte[0], 0));
        byte[] data = new byte[EditorLimits.CHUNK_BYTES + 7];
        for (int i = 0; i < data.length; i++) {
            data[i] = (byte) i;
        }
        List<byte[]> chunks = List.of(FlashDriveUploadPacket.slice(data, 0),
                FlashDriveUploadPacket.slice(data, 1));
        assertEquals(EditorLimits.CHUNK_BYTES, chunks.get(0).length);
        assertEquals(7, chunks.get(1).length);
        assertEquals(0, chunks.get(0)[0]);
        assertEquals((byte) (EditorLimits.CHUNK_BYTES & 0xFF), chunks.get(1)[0]);
        assertThrows(IllegalArgumentException.class, () -> FlashDriveUploadPacket.slice(data, 2));
        assertThrows(IllegalArgumentException.class, () -> FlashDriveUploadPacket.slice(data, -1));
        assertThrows(IllegalArgumentException.class,
                () -> FlashDriveUploadPacket.chunkCount(VirtualFileSystem.FLASH_CAPACITY + 1));
    }
}
