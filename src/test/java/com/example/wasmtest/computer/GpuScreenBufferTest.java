package com.example.wasmtest.computer;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for the server-side W x H cell matrix. */
class GpuScreenBufferTest {
    @Test
    void defaultsDimensionsAndPackedSize() {
        GpuScreenBuffer buffer = new GpuScreenBuffer();
        assertEquals(GpuScreenBuffer.DEFAULT_WIDTH, buffer.width());
        assertEquals(GpuScreenBuffer.DEFAULT_HEIGHT, buffer.height());
        assertEquals(GpuScreenBuffer.DEFAULT_WIDTH | (GpuScreenBuffer.DEFAULT_HEIGHT << 16),
                buffer.packedSize());
        assertFalse(buffer.cursorVisible());
        assertEquals(GpuScreenBuffer.DEFAULT_FG, buffer.currentForeground());
        assertEquals(GpuScreenBuffer.DEFAULT_BG, buffer.currentBackground());

        GpuScreenBuffer tooSmall = new GpuScreenBuffer(1, 1);
        assertEquals(GpuScreenBuffer.MIN_WIDTH, tooSmall.width());
        assertEquals(GpuScreenBuffer.MIN_HEIGHT, tooSmall.height());

        GpuScreenBuffer tooLarge = new GpuScreenBuffer(10_000, 10_000);
        assertEquals(GpuScreenBuffer.MAX_WIDTH, tooLarge.width());
        assertEquals(GpuScreenBuffer.MAX_HEIGHT, tooLarge.height());
    }

    @Test
    void textFillCopyAndCursorOperateOnCells() {
        GpuScreenBuffer buffer = new GpuScreenBuffer(20, 5);
        int fg = 0xFF112233;
        int bg = 0xFF445566;
        buffer.setForeground(fg);
        buffer.setBackground(bg);

        assertEquals(2, buffer.setText(1, 1, "AB"));
        GpuScreenBuffer.Snapshot snapshot = buffer.snapshot();
        assertEquals('A', snapshot.codepointAt(1, 1));
        assertEquals('B', snapshot.codepointAt(2, 1));
        assertEquals(GpuScreenBuffer.SPACE, snapshot.codepointAt(0, 1));
        assertEquals(fg, snapshot.foregrounds()[1 * 20 + 1]);
        assertEquals(bg, snapshot.backgrounds()[1 * 20 + 1]);

        // Text is clipped at the right edge of the row, not wrapped.
        assertEquals(1, buffer.setText(19, 1, "XYZ"));
        assertEquals('X', buffer.snapshot().codepointAt(19, 1));
        assertEquals(GpuScreenBuffer.SPACE, buffer.snapshot().codepointAt(0, 2));

        assertEquals(0, buffer.fill(0, 0, 3, 1, '*'));
        assertEquals('*', buffer.snapshot().codepointAt(0, 0));
        assertEquals('*', buffer.snapshot().codepointAt(2, 0));
        assertEquals(GpuScreenBuffer.SPACE, buffer.snapshot().codepointAt(3, 0));

        // Overlapping copy is snapshot-based.
        assertEquals(0, buffer.copy(0, 0, 4, 2, 1, 0));
        snapshot = buffer.snapshot();
        assertEquals('*', snapshot.codepointAt(1, 0));
        assertEquals('*', snapshot.codepointAt(3, 0));
        assertEquals(GpuScreenBuffer.SPACE, snapshot.codepointAt(1, 1));
        assertEquals('A', snapshot.codepointAt(2, 1));
        assertEquals('B', snapshot.codepointAt(3, 1));

        assertEquals(0, buffer.setCursor(4, 3, true));
        snapshot = buffer.snapshot();
        assertEquals(4, snapshot.cursorX());
        assertEquals(3, snapshot.cursorY());
        assertTrue(snapshot.cursorVisible());

        assertEquals(HostAbi.EINVAL, buffer.setCursor(20, 0, true));
        assertEquals(4, buffer.snapshot().cursorX());
        assertEquals(HostAbi.EINVAL, buffer.setText(-1, 0, "x"));
        assertEquals(HostAbi.EINVAL, buffer.setText(20, 0, "x"));
        assertEquals(HostAbi.EINVAL, buffer.setText(0, 5, "x"));
        assertEquals(HostAbi.EINVAL, buffer.fill(0, 0, -1, 1, '*'));
        assertEquals(HostAbi.EINVAL, buffer.fill(0, 0, 1, 1, 0xD800));
        assertEquals(HostAbi.EINVAL, buffer.copy(0, 0, 21, 1, 0, 0));
    }

    @Test
    void fillTreatsZeroAsSpaceAndClipsOutOfBounds() {
        GpuScreenBuffer buffer = new GpuScreenBuffer(20, 5);
        buffer.fill(0, 0, 20, 5, '*');
        assertEquals(0, buffer.fill(0, 0, 20, 5, 0));
        assertEquals(GpuScreenBuffer.SPACE, buffer.snapshot().codepointAt(10, 2));
        assertEquals(0, buffer.fill(-2, -2, 5, 5, '#'));
        assertEquals('#', buffer.snapshot().codepointAt(0, 0));
        assertEquals(GpuScreenBuffer.SPACE, buffer.snapshot().codepointAt(10, 2));
        assertEquals(HostAbi.EINVAL, buffer.fill(0, 0, 1, 1, 0x110000));
    }

    @Test
    void resizePreservesOverlapAndClampsCursor() {
        GpuScreenBuffer buffer = new GpuScreenBuffer(20, 5);
        buffer.setText(0, 0, "AB");
        buffer.setCursor(19, 4, true);
        buffer.resize(30, 10);
        assertEquals(30, buffer.width());
        assertEquals(10, buffer.height());
        assertEquals('A', buffer.snapshot().codepointAt(0, 0));
        assertEquals('B', buffer.snapshot().codepointAt(1, 0));
        assertEquals(GpuScreenBuffer.SPACE, buffer.snapshot().codepointAt(20, 0));
        assertEquals(19, buffer.cursorX());
        assertEquals(4, buffer.cursorY());

        buffer.setCursor(29, 9, true);
        buffer.resize(20, 5);
        assertEquals(19, buffer.cursorX());
        assertEquals(4, buffer.cursorY());
    }

    @Test
    void renderPlainLinesDrawsDefaultColorsAndSnapshotIsImmutable() {
        GpuScreenBuffer buffer = new GpuScreenBuffer(20, 5);
        buffer.setForeground(0xFF000001);
        buffer.setBackground(0xFF000002);
        buffer.renderPlainLines(List.of("hello", "world"), 5, 1, true);
        GpuScreenBuffer.Snapshot before = buffer.snapshot();
        assertEquals('h', before.codepointAt(0, 0));
        assertEquals('o', before.codepointAt(4, 0));
        assertEquals('w', before.codepointAt(0, 1));
        assertEquals(GpuScreenBuffer.DEFAULT_FG, before.foregrounds()[0]);
        assertEquals(GpuScreenBuffer.DEFAULT_BG, before.backgrounds()[0]);
        assertEquals(5, buffer.cursorX());
        assertEquals(1, buffer.cursorY());
        assertEquals(GpuScreenBuffer.DEFAULT_FG, buffer.currentForeground());
        assertEquals(GpuScreenBuffer.DEFAULT_BG, buffer.currentBackground());

        buffer.setText(0, 0, "X");
        assertEquals('h', before.codepointAt(0, 0), "snapshot must be isolated from later mutations");
        assertEquals('X', buffer.snapshot().codepointAt(0, 0));
    }

    @Test
    void revisionTracksMutationsAndProgramOwnership() {
        GpuScreenBuffer buffer = new GpuScreenBuffer(20, 5);
        long start = buffer.revision();
        buffer.setForeground(0xFF010203);
        assertTrue(buffer.revision() > start);
        assertFalse(buffer.isProgramOwned());
        long beforeOwned = buffer.revision();
        buffer.markProgramOwned();
        assertTrue(buffer.isProgramOwned());
        assertTrue(buffer.revision() > beforeOwned);
        long ownedRevision = buffer.revision();
        buffer.markProgramOwned();
        assertEquals(ownedRevision, buffer.revision(), "setting the same flag twice is not a mutation");
        buffer.clearProgramOwned();
        assertFalse(buffer.isProgramOwned());
    }

    @Test
    void diffReturnsOnlyChangedCellsAndNullOnDimensionChange() {
        GpuScreenBuffer buffer = new GpuScreenBuffer(20, 5);
        buffer.setText(0, 0, "AB");
        GpuScreenBuffer.Snapshot first = buffer.snapshot();
        assertEquals(0, GpuScreenBuffer.diff(first, buffer.snapshot()).size());

        buffer.setText(1, 1, "Z");
        List<GpuScreenBuffer.CellChange> changes =
                GpuScreenBuffer.diff(first, buffer.snapshot());
        assertNotNull(changes);
        assertEquals(1, changes.size());
        assertEquals(1 * 20 + 1, changes.get(0).index());
        assertEquals('Z', changes.get(0).codepoint());

        buffer.resize(30, 5);
        assertNull(GpuScreenBuffer.diff(first, buffer.snapshot()),
                "dimension change requires a full snapshot");
    }
}
