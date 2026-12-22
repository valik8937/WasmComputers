package com.example.wasmtest.computer;

import java.util.ArrayList;
import java.util.List;

/**
 * Server-side line editor used while a legacy v1 shell (core.wasm) is active. It turns raw
 * {@code ev_pull}-style input events into a command line, keeps command history and the
 * cursor position for the cell-grid prompt. Pure Java, so it is unit testable.
 */
public final class LegacyLineEditor {
    public static final int MAX_INPUT = 300;
    public static final int MAX_HISTORY = 100;

    private final StringBuilder input = new StringBuilder();
    private final List<String> history = new ArrayList<>();
    private int cursor;
    private int historyIndex = -1;
    private String historyDraft = "";

    public String text() {
        return input.toString();
    }

    public int length() {
        return input.length();
    }

    public int cursor() {
        return cursor;
    }

    public List<String> history() {
        return List.copyOf(history);
    }

    public void clearInput() {
        input.setLength(0);
        cursor = 0;
    }

    public void reset() {
        clearInput();
        history.clear();
        historyIndex = -1;
        historyDraft = "";
    }

    public void insertCodePoint(int codepoint) {
        if (!Character.isValidCodePoint(codepoint)
                || (codepoint >= 0xD800 && codepoint <= 0xDFFF)
                || codepoint < 32 || codepoint == 127 || codepoint == 0xA7) {
            return;
        }
        insertText(new String(Character.toChars(codepoint)));
    }

    public void insertText(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        String cleaned = text.replace("\r", "").replace("\n", " ").replace("\t", " ")
                .replace("\u00a7", "").replaceAll("[\\x00-\\x1f\\x7f]", "");
        if (cleaned.isEmpty()) {
            return;
        }
        int room = MAX_INPUT - input.length();
        if (room <= 0) {
            return;
        }
        if (cleaned.length() > room) {
            cleaned = cleaned.substring(0, room);
        }
        input.insert(cursor, cleaned);
        cursor += cleaned.length();
    }

    /**
     * Handles one key-down event.
     *
     * @return the submitted command line on Enter (possibly empty), or {@code null} when the
     *         key only edited the line or changed history
     */
    public String handleKey(int keyCode, int modifiers) {
        boolean ctrl = (modifiers & HostAbi.MOD_CTRL) != 0;
        switch (keyCode) {
            case HostAbi.KEY_ENTER, HostAbi.KEY_KP_ENTER -> {
                String line = input.toString();
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) {
                    history.add(trimmed);
                    if (history.size() > MAX_HISTORY) {
                        history.remove(0);
                    }
                }
                historyIndex = -1;
                historyDraft = "";
                input.setLength(0);
                cursor = 0;
                return line;
            }
            case HostAbi.KEY_BACKSPACE -> {
                if (cursor > 0) {
                    input.deleteCharAt(cursor - 1);
                    cursor--;
                }
            }
            case HostAbi.KEY_DELETE -> {
                if (cursor < input.length()) {
                    input.deleteCharAt(cursor);
                }
            }
            case HostAbi.KEY_LEFT -> cursor = ctrl ? 0 : Math.max(0, cursor - 1);
            case HostAbi.KEY_RIGHT -> cursor = ctrl
                    ? input.length() : Math.min(input.length(), cursor + 1);
            case HostAbi.KEY_HOME -> cursor = 0;
            case HostAbi.KEY_END -> cursor = input.length();
            case HostAbi.KEY_UP -> historyPrevious();
            case HostAbi.KEY_DOWN -> historyNext();
            default -> {
            }
        }
        return null;
    }

    private void historyPrevious() {
        if (history.isEmpty()) {
            return;
        }
        if (historyIndex == -1) {
            historyDraft = input.toString();
            historyIndex = history.size() - 1;
        } else if (historyIndex > 0) {
            historyIndex--;
        }
        input.setLength(0);
        input.append(history.get(historyIndex));
        cursor = input.length();
    }

    private void historyNext() {
        if (historyIndex == -1) {
            return;
        }
        if (historyIndex < history.size() - 1) {
            historyIndex++;
            input.setLength(0);
            input.append(history.get(historyIndex));
        } else {
            historyIndex = -1;
            input.setLength(0);
            input.append(historyDraft);
        }
        cursor = input.length();
    }
}
