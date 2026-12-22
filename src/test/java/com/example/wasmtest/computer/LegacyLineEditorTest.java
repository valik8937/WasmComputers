package com.example.wasmtest.computer;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for the server-side line editor used by the legacy v1 shell bridge. */
class LegacyLineEditorTest {
    @Test
    void editsTextMovesCursorAndSubmitsHistory() {
        LegacyLineEditor editor = new LegacyLineEditor();
        editor.insertText("helo");
        assertEquals("helo", editor.text());
        assertEquals(4, editor.cursor());

        assertNull(editor.handleKey(HostAbi.KEY_LEFT, 0));
        assertNull(editor.handleKey(HostAbi.KEY_LEFT, 0));
        editor.insertCodePoint('l');
        assertEquals("hello", editor.text());
        assertEquals(3, editor.cursor());

        assertNull(editor.handleKey(HostAbi.KEY_HOME, 0));
        assertEquals(0, editor.cursor());
        assertNull(editor.handleKey(HostAbi.KEY_RIGHT, HostAbi.MOD_CTRL));
        assertEquals(5, editor.cursor());
        assertNull(editor.handleKey(HostAbi.KEY_LEFT, HostAbi.MOD_CTRL));
        assertEquals(0, editor.cursor());

        assertEquals("hello", editor.handleKey(HostAbi.KEY_ENTER, 0));
        assertEquals("", editor.text());
        assertEquals(0, editor.cursor());
        assertEquals(List.of("hello"), editor.history());

        editor.insertText("world");
        assertEquals("world", editor.handleKey(HostAbi.KEY_KP_ENTER, 0));
        assertNull(editor.handleKey(HostAbi.KEY_UP, 0));
        assertEquals("world", editor.text());
        assertNull(editor.handleKey(HostAbi.KEY_UP, 0));
        assertEquals("hello", editor.text());
        assertNull(editor.handleKey(HostAbi.KEY_DOWN, 0));
        assertEquals("world", editor.text());
        assertNull(editor.handleKey(HostAbi.KEY_DOWN, 0));
        assertEquals("", editor.text());
    }

    @Test
    void backspaceAndDeleteRespectCursor() {
        LegacyLineEditor editor = new LegacyLineEditor();
        editor.insertText("abcd");
        editor.handleKey(HostAbi.KEY_LEFT, 0);
        editor.handleKey(HostAbi.KEY_LEFT, 0); // cursor between b and c
        editor.handleKey(HostAbi.KEY_BACKSPACE, 0);
        assertEquals("acd", editor.text());
        editor.handleKey(HostAbi.KEY_DELETE, 0);
        assertEquals("ad", editor.text());
        editor.handleKey(HostAbi.KEY_HOME, 0);
        editor.handleKey(HostAbi.KEY_BACKSPACE, 0);
        assertEquals("ad", editor.text(), "backspace at column 0 is a no-op");
        editor.handleKey(HostAbi.KEY_DELETE, 0);
        assertEquals("d", editor.text());
        editor.handleKey(HostAbi.KEY_END, 0);
        editor.handleKey(HostAbi.KEY_BACKSPACE, 0);
        assertEquals("", editor.text());
    }

    @Test
    void pasteIsSanitizedAndInputIsBounded() {
        LegacyLineEditor editor = new LegacyLineEditor();
        editor.insertText("a\nb\tc\r\u00a7d\u0001e");
        assertEquals("a b cde", editor.text());

        editor.insertCodePoint(0xA7);
        editor.insertCodePoint('\u0001');
        assertEquals("a b cde", editor.text(), "control characters are ignored");

        LegacyLineEditor bounded = new LegacyLineEditor();
        bounded.insertText("x".repeat(LegacyLineEditor.MAX_INPUT + 50));
        assertEquals(LegacyLineEditor.MAX_INPUT, bounded.length());
        bounded.insertText("y");
        assertEquals(LegacyLineEditor.MAX_INPUT, bounded.length());
    }

    @Test
    void historyIsCappedAndEmptySubmitIsStillReturned() {
        LegacyLineEditor editor = new LegacyLineEditor();
        assertEquals("", editor.handleKey(HostAbi.KEY_ENTER, 0));
        assertTrue(editor.history().isEmpty());
        for (int i = 0; i < LegacyLineEditor.MAX_HISTORY + 10; i++) {
            editor.insertText("cmd" + i);
            assertEquals("cmd" + i, editor.handleKey(HostAbi.KEY_ENTER, 0));
        }
        assertEquals(LegacyLineEditor.MAX_HISTORY, editor.history().size());
        assertEquals("cmd10", editor.history().get(0));
        assertEquals("cmd109", editor.history().get(LegacyLineEditor.MAX_HISTORY - 1));
    }
}
