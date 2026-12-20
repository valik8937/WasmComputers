package com.example.wasmtest.computer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Scrolling text buffer of the computer terminal. Pure Java so it can be unit tested.
 */
public final class TerminalBuffer {
    public static final int MAX_LINES = 200;
    public static final int MAX_LINE_LENGTH = 160;

    private final ArrayDeque<String> lines = new ArrayDeque<>();
    private final StringBuilder current = new StringBuilder();
    private StringBuilder capture;

    public synchronized void write(String text) {
        if (text == null) {
            return;
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r') {
                continue;
            }
            if (capture != null) {
                if (c == '\n' || c >= ' ') {
                    capture.append(c);
                } else if (c == '\t') {
                    capture.append("    ");
                }
                continue;
            }
            if (c == '\n') {
                pushCurrent();
            } else if (c == '\t') {
                append("    ");
            } else if (c >= ' ') {
                current.append(c);
                trimCurrent();
            }
        }
    }

    /** Starts redirecting all terminal output into an internal text buffer. */
    public synchronized void beginCapture() {
        capture = new StringBuilder();
    }

    /** Finishes capturing output and returns everything written since {@link #beginCapture()}. */
    public synchronized String endCapture() {
        if (capture == null) {
            return "";
        }
        String captured = capture.toString();
        capture = null;
        return captured;
    }

    private void append(String s) {
        if (current.length() < MAX_LINE_LENGTH) {
            int room = MAX_LINE_LENGTH - current.length();
            current.append(s, 0, Math.min(room, s.length()));
        }
    }

    private void trimCurrent() {
        if (current.length() > MAX_LINE_LENGTH) {
            current.setLength(MAX_LINE_LENGTH);
        }
    }

    private void pushCurrent() {
        lines.addLast(current.toString());
        current.setLength(0);
        while (lines.size() > MAX_LINES) {
            lines.removeFirst();
        }
    }

    public synchronized void println(String line) {
        write(line);
        write("\n");
    }

    /** Moves any pending partial line into the completed line list. */
    public synchronized void flushLine() {
        if (current.length() > 0) {
            pushCurrent();
        }
    }

    /** Ensures the next output starts on a fresh line. */
    public synchronized void ensureNewline() {
        if (current.length() > 0) {
            pushCurrent();
        }
    }

    public synchronized void clear() {
        lines.clear();
        current.setLength(0);
    }

    /** Snapshot of all visible lines, including a pending partial line. */
    public synchronized List<String> lines() {
        List<String> out = new ArrayList<>(lines.size() + 1);
        out.addAll(lines);
        if (current.length() > 0) {
            out.add(current.toString());
        }
        return out;
    }

    public synchronized boolean isEmpty() {
        return lines.isEmpty() && current.length() == 0;
    }

    public synchronized String serialize() {
        flushLine();
        return String.join("\n", lines);
    }

    public synchronized void deserialize(String text) {
        clear();
        if (text != null) {
            write(text);
        }
    }
}
