package com.example.wasmtest.computer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Server-side screen matrix: {@code width x height} cells, each with a Unicode code point,
 * foreground ARGB colour and background ARGB colour, plus the cursor position/visibility.
 *
 * <p>All mutators are synchronized because guest code draws from a worker thread while the
 * server thread snapshots the screen for delta packets. Pure Java, so it is unit testable.</p>
 */
public final class GpuScreenBuffer {
    public static final int DEFAULT_WIDTH = 80;
    public static final int DEFAULT_HEIGHT = 25;
    public static final int MIN_WIDTH = 20;
    public static final int MAX_WIDTH = 160;
    public static final int MIN_HEIGHT = 5;
    public static final int MAX_HEIGHT = 60;
    public static final int SPACE = ' ';
    public static final int DEFAULT_FG = 0xFFE0E0E0;
    public static final int DEFAULT_BG = 0xFF0A0F13;
    /** Maximum UTF-8 payload accepted by one {@code gpu_set_text} call. */
    public static final int MAX_TEXT_BYTES = 64 * 1024;

    /** One changed cell in a delta or one cell in a full snapshot. */
    public record CellChange(int index, int codepoint, int foreground, int background) {
    }

    /** Immutable copy of the screen used for diffing and networking. */
    public record Snapshot(int width, int height, int cursorX, int cursorY, boolean cursorVisible,
                            int[] codepoints, int[] foregrounds, int[] backgrounds) {
        public Snapshot {
            codepoints = codepoints == null ? new int[0] : codepoints.clone();
            foregrounds = foregrounds == null ? new int[0] : foregrounds.clone();
            backgrounds = backgrounds == null ? new int[0] : backgrounds.clone();
        }

        public int size() {
            return width * height;
        }

        public int codepointAt(int x, int y) {
            if (x < 0 || y < 0 || x >= width || y >= height) {
                return SPACE;
            }
            return codepoints[y * width + x];
        }
    }

    /**
     * Returns the changed cells between two snapshots of equal size, or {@code null} when
     * the dimensions differ (the caller must then send a full snapshot).
     */
    public static List<CellChange> diff(Snapshot previous, Snapshot current) {
        if (previous == null || previous.width() != current.width()
                || previous.height() != current.height()) {
            return null;
        }
        List<CellChange> changes = new ArrayList<>();
        for (int i = 0; i < current.size(); i++) {
            int codepoint = current.codepoints()[i];
            int foreground = current.foregrounds()[i];
            int background = current.backgrounds()[i];
            if (previous.codepoints()[i] != codepoint
                    || previous.foregrounds()[i] != foreground
                    || previous.backgrounds()[i] != background) {
                changes.add(new CellChange(i, codepoint, foreground, background));
            }
        }
        return changes;
    }

    private int width;
    private int height;
    private int[] codepoints;
    private int[] foregrounds;
    private int[] backgrounds;
    private int currentFg = DEFAULT_FG;
    private int currentBg = DEFAULT_BG;
    private int cursorX;
    private int cursorY;
    private boolean cursorVisible;
    private volatile boolean programOwned;
    private volatile long revision;

    public GpuScreenBuffer() {
        this(DEFAULT_WIDTH, DEFAULT_HEIGHT);
    }

    public GpuScreenBuffer(int width, int height) {
        this.width = clampWidth(width);
        this.height = clampHeight(height);
        allocate();
        clearInternal();
    }

    public static int clampWidth(int width) {
        return Math.max(MIN_WIDTH, Math.min(MAX_WIDTH, width));
    }

    public static int clampHeight(int height) {
        return Math.max(MIN_HEIGHT, Math.min(MAX_HEIGHT, height));
    }

    private void allocate() {
        int size = width * height;
        codepoints = new int[size];
        foregrounds = new int[size];
        backgrounds = new int[size];
    }

    private void clearInternal() {
        Arrays.fill(codepoints, SPACE);
        Arrays.fill(foregrounds, DEFAULT_FG);
        Arrays.fill(backgrounds, DEFAULT_BG);
    }

    public synchronized int width() {
        return width;
    }

    public synchronized int height() {
        return height;
    }

    /** Packed for {@code env.gpu_size}: low 16 bits = width, high 16 bits = height. */
    public synchronized int packedSize() {
        return (width & 0xFFFF) | ((height & 0xFFFF) << 16);
    }

    public synchronized int cursorX() {
        return cursorX;
    }

    public synchronized int cursorY() {
        return cursorY;
    }

    public synchronized boolean cursorVisible() {
        return cursorVisible;
    }

    public synchronized int currentForeground() {
        return currentFg;
    }

    public synchronized int currentBackground() {
        return currentBg;
    }

    public boolean isProgramOwned() {
        return programOwned;
    }

    public synchronized void markProgramOwned() {
        if (!programOwned) {
            programOwned = true;
            revision++;
        }
    }

    public synchronized void clearProgramOwned() {
        if (programOwned) {
            programOwned = false;
            revision++;
        }
    }

    /** Monotonic counter of screen mutations; used by the block entity to schedule syncs. */
    public long revision() {
        return revision;
    }

    public synchronized void setForeground(int color) {
        this.currentFg = color;
        revision++;
    }

    public synchronized void setBackground(int color) {
        this.currentBg = color;
        revision++;
    }

    public synchronized void clear() {
        clearInternal();
        currentFg = DEFAULT_FG;
        currentBg = DEFAULT_BG;
        cursorX = 0;
        cursorY = 0;
        cursorVisible = false;
        revision++;
    }

    /**
     * Resizes the screen, preserving overlapping cells. New cells are spaces with default
     * colours. The cursor is clamped into the new bounds.
     */
    public synchronized void resize(int newWidth, int newHeight) {
        int clampedWidth = clampWidth(newWidth);
        int clampedHeight = clampHeight(newHeight);
        if (clampedWidth == width && clampedHeight == height) {
            return;
        }
        int[] newCodepoints = new int[clampedWidth * clampedHeight];
        int[] newForegrounds = new int[clampedWidth * clampedHeight];
        int[] newBackgrounds = new int[clampedWidth * clampedHeight];
        Arrays.fill(newCodepoints, SPACE);
        Arrays.fill(newForegrounds, DEFAULT_FG);
        Arrays.fill(newBackgrounds, DEFAULT_BG);
        int copyWidth = Math.min(width, clampedWidth);
        int copyHeight = Math.min(height, clampedHeight);
        for (int row = 0; row < copyHeight; row++) {
            int oldStart = row * width;
            int newStart = row * clampedWidth;
            System.arraycopy(codepoints, oldStart, newCodepoints, newStart, copyWidth);
            System.arraycopy(foregrounds, oldStart, newForegrounds, newStart, copyWidth);
            System.arraycopy(backgrounds, oldStart, newBackgrounds, newStart, copyWidth);
        }
        this.width = clampedWidth;
        this.height = clampedHeight;
        this.codepoints = newCodepoints;
        this.foregrounds = newForegrounds;
        this.backgrounds = newBackgrounds;
        this.cursorX = Math.max(0, Math.min(this.width - 1, cursorX));
        this.cursorY = Math.max(0, Math.min(this.height - 1, cursorY));
        revision++;
    }

    /**
     * Writes text starting at {@code (x, y)} using the current fg/bg colours. Text is clipped
     * at the right edge of that row (no wrapping) and at the bottom of the screen.
     *
     * @return number of code points (cells) written, or a negative errno
     */
    public synchronized int setText(int x, int y, String text) {
        if (x < 0 || x >= width || y < 0 || y >= height) {
            return HostAbi.EINVAL;
        }
        if (text == null || text.isEmpty()) {
            return 0;
        }
        int column = x;
        int written = 0;
        for (int i = 0; i < text.length(); ) {
            int codepoint = text.codePointAt(i);
            i += Character.charCount(codepoint);
            if (column >= width) {
                break;
            }
            int index = y * width + column;
            codepoints[index] = codepoint;
            foregrounds[index] = currentFg;
            backgrounds[index] = currentBg;
            column++;
            written++;
        }
        revision++;
        return written;
    }

    /**
     * Fills the intersection of {@code (x, y, w, h)} with the screen using {@code ch} (0 is
     * treated as a space) and the current fg/bg colours.
     *
     * @return 0 or a negative errno
     */
    public synchronized int fill(int x, int y, int w, int h, int ch) {
        if (w < 0 || h < 0) {
            return HostAbi.EINVAL;
        }
        int glyph = ch == 0 ? SPACE : ch;
        if (!Character.isValidCodePoint(glyph) || (glyph >= 0xD800 && glyph <= 0xDFFF)) {
            return HostAbi.EINVAL;
        }
        if (w == 0 || h == 0) {
            return 0;
        }
        long startX = Math.max(0L, (long) x);
        long startY = Math.max(0L, (long) y);
        long endX = Math.min((long) width, (long) x + w);
        long endY = Math.min((long) height, (long) y + h);
        if (startX >= endX || startY >= endY) {
            return 0;
        }
        for (int row = (int) startY; row < (int) endY; row++) {
            int base = row * width;
            for (int column = (int) startX; column < (int) endX; column++) {
                int index = base + column;
                codepoints[index] = glyph;
                foregrounds[index] = currentFg;
                backgrounds[index] = currentBg;
            }
        }
        revision++;
        return 0;
    }

    /**
     * Copies a {@code w x h} rectangle from {@code (x, y)} to {@code (tx, ty)}. Overlap is
     * safe because the source is snapshotted first; areas outside the screen are clipped.
     *
     * @return 0 or a negative errno
     */
    public synchronized int copy(int x, int y, int w, int h, int tx, int ty) {
        if (w < 0 || h < 0) {
            return HostAbi.EINVAL;
        }
        if (w == 0 || h == 0) {
            return 0;
        }
        if (w > width || h > height) {
            return HostAbi.EINVAL;
        }
        int[] sourceCodepoints = new int[w * h];
        int[] sourceForegrounds = new int[w * h];
        int[] sourceBackgrounds = new int[w * h];
        for (int row = 0; row < h; row++) {
            for (int column = 0; column < w; column++) {
                int sx = x + column;
                int sy = y + row;
                int target = row * w + column;
                if (sx >= 0 && sx < width && sy >= 0 && sy < height) {
                    int source = sy * width + sx;
                    sourceCodepoints[target] = codepoints[source];
                    sourceForegrounds[target] = foregrounds[source];
                    sourceBackgrounds[target] = backgrounds[source];
                } else {
                    sourceCodepoints[target] = SPACE;
                    sourceForegrounds[target] = DEFAULT_FG;
                    sourceBackgrounds[target] = DEFAULT_BG;
                }
            }
        }
        for (int row = 0; row < h; row++) {
            for (int column = 0; column < w; column++) {
                int dx = tx + column;
                int dy = ty + row;
                if (dx < 0 || dx >= width || dy < 0 || dy >= height) {
                    continue;
                }
                int source = row * w + column;
                int target = dy * width + dx;
                codepoints[target] = sourceCodepoints[source];
                foregrounds[target] = sourceForegrounds[source];
                backgrounds[target] = sourceBackgrounds[source];
            }
        }
        revision++;
        return 0;
    }

    /** Sets the cursor position/visibility. @return 0 or a negative errno */
    public synchronized int setCursor(int x, int y, boolean visible) {
        if (x < 0 || x >= width || y < 0 || y >= height) {
            return HostAbi.EINVAL;
        }
        this.cursorX = x;
        this.cursorY = y;
        this.cursorVisible = visible;
        revision++;
        return 0;
    }

    /**
     * Renders plain text lines into the cell matrix (used by the legacy v1 text bridge).
     * Does not mark the buffer as program-owned.
     */
    public synchronized void renderPlainLines(List<String> lines, int cursorX, int cursorY,
                                               boolean cursorVisible) {
        clearInternal();
        int row = 0;
        if (lines != null) {
            for (String line : lines) {
                if (row >= height) {
                    break;
                }
                if (line != null) {
                    int column = 0;
                    for (int i = 0; i < line.length() && column < width; ) {
                        int codepoint = line.codePointAt(i);
                        i += Character.charCount(codepoint);
                        codepoints[row * width + column] = codepoint;
                        column++;
                    }
                }
                row++;
            }
        }
        this.currentFg = DEFAULT_FG;
        this.currentBg = DEFAULT_BG;
        this.cursorX = Math.max(0, Math.min(width - 1, cursorX));
        this.cursorY = Math.max(0, Math.min(height - 1, cursorY));
        this.cursorVisible = cursorVisible;
        revision++;
    }

    public synchronized Snapshot snapshot() {
        return new Snapshot(width, height, cursorX, cursorY, cursorVisible,
                codepoints, foregrounds, backgrounds);
    }
}
