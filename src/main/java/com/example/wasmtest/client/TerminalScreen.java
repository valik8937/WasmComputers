package com.example.wasmtest.client;

import com.example.wasmtest.computer.EditorLimits;
import com.example.wasmtest.computer.GpuScreenBuffer;
import com.example.wasmtest.computer.TerminalMenu;
import com.example.wasmtest.computer.VirtualFileSystem;
import com.example.wasmtest.i18n.ModLang;
import com.example.wasmtest.network.ModNetwork;
import com.example.wasmtest.network.TerminalRawInputPacket;
import com.example.wasmtest.network.TerminalSaveProgramPacket;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import org.lwjgl.glfw.GLFW;

import java.util.UUID;

/**
 * Full-screen WASM-OS terminal opened from a Monitor block.
 *
 * <p>The client only renders the server's cell matrix and cursor and sends raw input
 * events (key down, character, paste, scroll, resize, interrupt). All input editing and
 * output are owned by the WASM guest; the built-in text/WAT editor remains a local modal
 * overlay. Mouse selection is client-side and survives screen updates.</p>
 */
public class TerminalScreen extends Screen implements MenuAccess<TerminalMenu> {
    private static final int BG_COLOR = 0xE80A0F13;
    private static final int BORDER_COLOR = 0xFF1A8F9E;
    private static final int SEPARATOR_COLOR = 0xFF1F343B;
    private static final int TEXT_COLOR = 0xFFE0E0E0;
    private static final int ECHO_COLOR = 0xFF7CFC9A;
    private static final int ERROR_COLOR = 0xFFFF6B6B;
    private static final int BUSY_COLOR = 0xFFFFD166;
    private static final int DIM_COLOR = 0xFF8A949E;
    private static final int TITLE_COLOR = 0xFF7FE7F2;
    private static final int SELECTION_COLOR = 0x9950A0FF;
    private static final int LINE_HEIGHT = 10;
    private static final int FRAME_MARGIN = 14;
    private static final int FRAME_TOP = 10;
    private static final int GRID_INSET_X = 8;
    private static final int GRID_TOP_OFFSET = 21;
    private static final int GRID_BOTTOM_INSET = 6;

    private final TerminalMenu menu;
    private final BlockPos casePos;
    private final String[] asciiGlyphs = new String[128];
    private final int[] asciiWidths = new int[128];
    private final int[] rowX = new int[GpuScreenBuffer.MAX_WIDTH + 1];

    // Last rendered cell-grid layout, used to map mouse coordinates to cells.
    private int lastGridLeft;
    private int lastGridTop;
    private int lastColumns;
    private int lastRows;

    private boolean draggingSelection;
    private int selectionAnchorCol = -1;
    private int selectionAnchorRow = -1;
    private int selectionEndCol = -1;
    private int selectionEndRow = -1;

    private int requestedColumns = -1;
    private int requestedRows = -1;

    private boolean editorOpen;
    private EditBox fileNameBox;
    private MultiLineEditBox codeBox;
    private Button saveButton;
    private Button closeButton;
    private int editorX;
    private int editorY;
    private int editorW;
    private int editorH;
    private String savedFileName = "main.wat";
    private String savedCode = "";
    private String editorStatus = "";
    private boolean editorStatusOk = true;
    private boolean editorReadOnly;
    private boolean updatingCodeBox;

    public TerminalScreen(TerminalMenu menu, Inventory inventory, Component title) {
        super(title);
        this.menu = menu;
        this.casePos = menu.getCasePos();
    }

    @Override
    public TerminalMenu getMenu() {
        return this.menu;
    }

    @Override
    protected void init() {
        boolean reopenEditor = this.editorOpen;
        String code = this.savedCode;
        String name = this.savedFileName;
        if (reopenEditor && this.codeBox != null) {
            code = this.codeBox.getValue();
        }
        if (reopenEditor && this.fileNameBox != null) {
            name = this.fileNameBox.getValue();
        }
        super.init();
        this.fileNameBox = null;
        this.codeBox = null;
        this.saveButton = null;
        this.closeButton = null;
        if (reopenEditor) {
            this.savedCode = code;
            this.savedFileName = name;
            this.editorOpen = false;
            openEditorPanel();
        }
        requestGridSize();
    }

    private int nominalCellWidth() {
        return Math.max(4, this.font.width("M"));
    }

    private void requestGridSize() {
        int cellWidth = nominalCellWidth();
        int gridLeft = FRAME_MARGIN + GRID_INSET_X;
        int gridRight = this.width - FRAME_MARGIN - GRID_INSET_X;
        int gridTop = FRAME_TOP + GRID_TOP_OFFSET;
        int gridBottom = this.height - FRAME_TOP - GRID_BOTTOM_INSET;
        int columns = Math.max(GpuScreenBuffer.MIN_WIDTH, Math.min(GpuScreenBuffer.MAX_WIDTH,
                Math.max(1, (gridRight - gridLeft) / Math.max(1, cellWidth))));
        int rows = Math.max(GpuScreenBuffer.MIN_HEIGHT, Math.min(GpuScreenBuffer.MAX_HEIGHT,
                Math.max(1, (gridBottom - gridTop) / LINE_HEIGHT)));
        if (columns != requestedColumns || rows != requestedRows) {
            requestedColumns = columns;
            requestedRows = rows;
            ModNetwork.sendToServer(TerminalRawInputPacket.resize(this.menu.containerId, columns, rows));
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics);
        ClientTerminalState.State state = ClientTerminalState.get(this.casePos);
        this.drawTerminal(graphics, state);
        if (this.editorOpen) {
            this.drawEditorOverlay(graphics);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void drawTerminal(GuiGraphics graphics, ClientTerminalState.State state) {
        int left = FRAME_MARGIN;
        int top = FRAME_TOP;
        int right = this.width - FRAME_MARGIN;
        int bottom = this.height - FRAME_TOP;
        graphics.fill(left, top, right, bottom, BG_COLOR);
        graphics.fill(left, top, right, top + 1, BORDER_COLOR);
        graphics.fill(left, bottom - 1, right, bottom, BORDER_COLOR);
        graphics.fill(left, top, left + 1, bottom, BORDER_COLOR);
        graphics.fill(right - 1, top, right, bottom, BORDER_COLOR);

        // Header
        graphics.drawString(this.font, this.title.getString(), left + 8, top + 4, TITLE_COLOR, false);
        String status = Component.translatable(state.busy()
                ? "gui.wasmtest.terminal.status.running"
                : (state.powered() ? "gui.wasmtest.terminal.status.online" : "gui.wasmtest.terminal.status.offline")).getString();
        int statusColor = state.busy() ? BUSY_COLOR : (state.powered() ? ECHO_COLOR : ERROR_COLOR);
        graphics.drawString(this.font, status, right - 8 - this.font.width(status), top + 4, statusColor, false);
        graphics.fill(left + 6, top + 15, right - 6, top + 16, SEPARATOR_COLOR);

        if (!state.powered()) {
            String off = Component.translatable("gui.wasmtest.terminal.off").getString();
            String offHint = Component.translatable("gui.wasmtest.terminal.off_hint").getString();
            int midX = (left + right) / 2;
            int midY = (top + bottom) / 2;
            graphics.drawCenteredString(this.font, off, midX, midY - 12, ERROR_COLOR);
            graphics.drawCenteredString(this.font, offHint, midX, midY + 2, DIM_COLOR);
            this.lastColumns = 0;
            this.lastRows = 0;
            return;
        }

        int gridLeft = FRAME_MARGIN + GRID_INSET_X;
        int gridTop = FRAME_TOP + GRID_TOP_OFFSET;
        int gridRight = this.width - FRAME_MARGIN - GRID_INSET_X;
        int gridBottom = this.height - FRAME_TOP - GRID_BOTTOM_INSET;
        int cellHeight = LINE_HEIGHT;
        int nominalWidth = nominalCellWidth();
        int columns = state.width();
        int rows = state.height();
        int visibleColumns = Math.min(columns, Math.max(0, (gridRight - gridLeft) / Math.max(1, nominalWidth)));
        int visibleRows = Math.min(rows, Math.max(0, (gridBottom - gridTop) / cellHeight));
        this.lastGridLeft = gridLeft;
        this.lastGridTop = gridTop;
        this.lastColumns = visibleColumns;
        this.lastRows = visibleRows;
        if (visibleColumns <= 0 || visibleRows <= 0) {
            return;
        }

        int[] selection = orderedSelection(visibleColumns, visibleRows);
        graphics.enableScissor(gridLeft, gridTop, gridRight, gridBottom);
        int cursorPixelX = -1;
        for (int row = 0; row < visibleRows; row++) {
            int y = gridTop + row * cellHeight;
            int x = gridLeft;
            for (int col = 0; col < visibleColumns; col++) {
                this.rowX[col] = x;
                int codepoint = state.codepointAt(col, row);
                x += glyphWidth(codepoint == 0 ? GpuScreenBuffer.SPACE : codepoint);
            }
            this.rowX[visibleColumns] = x;
            if (row == state.cursorY() && state.cursorX() >= 0
                    && state.cursorX() < visibleColumns) {
                cursorPixelX = this.rowX[state.cursorX()];
            }
            // Background runs sized by natural glyph widths.
            int column = 0;
            while (column < visibleColumns) {
                int background = state.backgroundAt(column, row);
                int runStart = column;
                column++;
                while (column < visibleColumns && state.backgroundAt(column, row) == background) {
                    column++;
                }
                graphics.fill(this.rowX[runStart], y, this.rowX[column], y + cellHeight, background);
            }
            // Selection highlight (independent of incoming deltas).
            if (selection != null && row >= selection[0] && row <= selection[2]) {
                int from = row == selection[0] ? selection[1] : 0;
                int to = row == selection[2] ? selection[3] : visibleColumns - 1;
                if (to >= from) {
                    graphics.fill(this.rowX[from], y, this.rowX[to + 1], y + cellHeight, SELECTION_COLOR);
                }
            }
            // Text runs grouped by foreground colour; natural font widths avoid artificial gaps.
            column = 0;
            while (column < visibleColumns) {
                int foreground = state.foregroundAt(column, row);
                int runStart = column;
                StringBuilder text = new StringBuilder();
                while (column < visibleColumns && state.foregroundAt(column, row) == foreground) {
                    int codepoint = state.codepointAt(column, row);
                    if (codepoint <= 0 || codepoint == GpuScreenBuffer.SPACE) {
                        text.append(' ');
                    } else {
                        text.append(glyph(codepoint));
                    }
                    column++;
                }
                if (!isBlank(text)) {
                    graphics.drawString(this.font, text.toString(), this.rowX[runStart], y, foreground, false);
                }
            }
        }
        graphics.disableScissor();

        if (state.cursorVisible() && cursorPixelX >= 0
                && (System.currentTimeMillis() / 500L) % 2L == 0L) {
            int py = gridTop + state.cursorY() * cellHeight;
            graphics.fill(cursorPixelX, py, cursorPixelX + 1, py + cellHeight - 1, TITLE_COLOR);
        }
    }

    private static boolean isBlank(StringBuilder text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) != ' ') {
                return false;
            }
        }
        return true;
    }

    private String glyph(int codepoint) {
        if (codepoint >= 32 && codepoint < 128) {
            String cached = this.asciiGlyphs[codepoint];
            if (cached == null) {
                cached = String.valueOf((char) codepoint);
                this.asciiGlyphs[codepoint] = cached;
            }
            return cached;
        }
        if (!Character.isValidCodePoint(codepoint)
                || (codepoint >= 0xD800 && codepoint <= 0xDFFF)) {
            return " ";
        }
        return new String(Character.toChars(codepoint));
    }

    private int glyphWidth(int codepoint) {
        if (codepoint >= 32 && codepoint < 128) {
            int cached = this.asciiWidths[codepoint];
            if (cached == 0) {
                cached = Math.max(1, this.font.width(String.valueOf((char) codepoint)));
                this.asciiWidths[codepoint] = cached;
            }
            return cached;
        }
        if (!Character.isValidCodePoint(codepoint)
                || (codepoint >= 0xD800 && codepoint <= 0xDFFF)) {
            return Math.max(1, this.font.width(" "));
        }
        return Math.max(1, this.font.width(new String(Character.toChars(codepoint))));
    }

    // ------------------------------------------------------------------
    // Selection (cell coordinates; survives incoming screen updates)
    // ------------------------------------------------------------------

    private int[] orderedSelection(int maxColumns, int maxRows) {
        if (selectionAnchorCol < 0 || selectionAnchorRow < 0
                || selectionEndCol < 0 || selectionEndRow < 0
                || maxColumns <= 0 || maxRows <= 0) {
            return null;
        }
        int row1 = Math.max(0, Math.min(maxRows - 1, selectionAnchorRow));
        int col1 = Math.max(0, Math.min(maxColumns - 1, selectionAnchorCol));
        int row2 = Math.max(0, Math.min(maxRows - 1, selectionEndRow));
        int col2 = Math.max(0, Math.min(maxColumns - 1, selectionEndCol));
        if (row1 > row2 || (row1 == row2 && col1 > col2)) {
            int tmpRow = row1;
            row1 = row2;
            row2 = tmpRow;
            int tmpCol = col1;
            col1 = col2;
            col2 = tmpCol;
        }
        return new int[]{row1, col1, row2, col2};
    }

    private void clearSelection() {
        this.selectionAnchorCol = -1;
        this.selectionAnchorRow = -1;
        this.selectionEndCol = -1;
        this.selectionEndRow = -1;
        this.draggingSelection = false;
    }

    private int[] mouseToCell(double mouseX, double mouseY, boolean clamp) {
        if (lastColumns <= 0 || lastRows <= 0) {
            return null;
        }
        if (!clamp && mouseX < lastGridLeft) {
            return null;
        }
        int row = (int) Math.floor((mouseY - lastGridTop) / (double) LINE_HEIGHT);
        if (!clamp && (row < 0 || row >= lastRows)) {
            return null;
        }
        row = Math.max(0, Math.min(lastRows - 1, row));
        ClientTerminalState.State state = ClientTerminalState.get(this.casePos);
        if (state.width() <= 0) {
            return null;
        }
        double x = lastGridLeft;
        int chosen = -1;
        for (int col = 0; col < lastColumns; col++) {
            int codepoint = state.codepointAt(col, row);
            int width = glyphWidth(codepoint == 0 ? GpuScreenBuffer.SPACE : codepoint);
            if (mouseX < x + width / 2.0D) {
                chosen = col;
                break;
            }
            x += width;
        }
        if (chosen < 0) {
            if (!clamp && mouseX >= x) {
                return null;
            }
            chosen = lastColumns - 1;
        }
        return new int[]{chosen, row};
    }

    private String selectedText() {
        ClientTerminalState.State state = ClientTerminalState.get(this.casePos);
        int[] range = orderedSelection(state.width(), state.height());
        if (range == null) {
            return "";
        }
        StringBuilder result = new StringBuilder();
        for (int row = range[0]; row <= range[2]; row++) {
            int from = row == range[0] ? range[1] : 0;
            int to = row == range[2] ? range[3] : state.width() - 1;
            StringBuilder line = new StringBuilder();
            for (int col = from; col <= to; col++) {
                int codepoint = state.codepointAt(col, row);
                if (codepoint == 0) {
                    line.append(' ');
                } else {
                    line.appendCodePoint(codepoint);
                }
            }
            int end = line.length();
            while (end > 0 && line.charAt(end - 1) == ' ') {
                end--;
            }
            result.append(line, 0, end);
            if (row < range[2]) {
                result.append('\n');
            }
        }
        return result.toString();
    }

    private boolean copySelection() {
        String text = selectedText();
        if (text.isEmpty()) {
            return false;
        }
        if (this.minecraft != null) {
            this.minecraft.keyboardHandler.setClipboard(text);
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Editor overlay
    // ------------------------------------------------------------------

    private void openEditor() {
        if (this.editorOpen && this.codeBox != null) {
            return;
        }
        this.editorReadOnly = false;
        openEditorPanel();
    }

    /** Opens (or replaces) the editor with the given path and content; used by {@code micro}. */
    public void onOpenEditor(String path, String content, boolean readOnly) {
        if (this.editorOpen) {
            closeEditor();
        }
        this.editorReadOnly = readOnly;
        this.savedFileName = path == null || path.isEmpty() ? VirtualFileSystem.editorFileName("") : path;
        String safeContent = content == null ? "" : content;
        if (EditorLimits.utf8Length(safeContent) > EditorLimits.MAX_BYTES) {
            safeContent = EditorLimits.truncateUtf8(safeContent, EditorLimits.MAX_BYTES);
        }
        this.savedCode = safeContent;
        openEditorPanel();
    }

    private void openEditorPanel() {
        this.editorOpen = true;
        this.editorStatus = "";
        this.editorStatusOk = true;
        if (this.editorReadOnly) {
            this.editorStatus = Component.translatable("gui.wasmtest.editor.readonly_binary").getString();
            this.editorStatusOk = false;
        }
        this.editorW = Math.max(280, Math.min(440, this.width - 30));
        this.editorH = Math.max(190, Math.min(300, this.height - 30));
        this.editorX = (this.width - this.editorW) / 2;
        this.editorY = (this.height - this.editorH) / 2;

        int codeHeight = Math.max(60, this.editorH - 104);
        this.fileNameBox = new EditBox(this.font, this.editorX + 72, this.editorY + 24, this.editorW - 82, 16,
                Component.translatable("gui.wasmtest.editor.filename"));
        this.fileNameBox.setMaxLength(EditorLimits.MAX_NAME_CHARS);
        this.fileNameBox.setValue(this.savedFileName);
        this.fileNameBox.setHint(Component.translatable("gui.wasmtest.editor.filename"));
        this.fileNameBox.setResponder(value -> this.savedFileName = VirtualFileSystem.editorFileName(value));
        this.fileNameBox.setEditable(!this.editorReadOnly);
        this.addRenderableWidget(this.fileNameBox);

        this.codeBox = new MultiLineEditBox(this.font, this.editorX + 10, this.editorY + 48, this.editorW - 20, codeHeight,
                Component.translatable("gui.wasmtest.editor.hint"), Component.literal(""));
        this.codeBox.setCharacterLimit(EditorLimits.MAX_BYTES);
        this.codeBox.setValueListener(value -> {
            if (this.editorReadOnly) {
                this.updatingCodeBox = true;
                try {
                    this.codeBox.setValue(this.savedCode);
                } finally {
                    this.updatingCodeBox = false;
                }
                return;
            }
            if (this.updatingCodeBox) {
                this.savedCode = value;
                return;
            }
            if (EditorLimits.utf8Length(value) > EditorLimits.MAX_BYTES) {
                String truncated = EditorLimits.truncateUtf8(value, EditorLimits.MAX_BYTES);
                this.savedCode = truncated;
                this.editorStatus = Component.translatable("gui.wasmtest.editor.limit_reached",
                        ModLang.formatBytes(EditorLimits.MAX_BYTES)).getString();
                this.editorStatusOk = false;
                this.updatingCodeBox = true;
                try {
                    this.codeBox.setValue(truncated);
                } finally {
                    this.updatingCodeBox = false;
                }
            } else {
                this.savedCode = value;
            }
        });
        this.updatingCodeBox = true;
        try {
            this.codeBox.setValue(this.savedCode);
        } finally {
            this.updatingCodeBox = false;
        }
        this.codeBox.active = !this.editorReadOnly;
        this.addRenderableWidget(this.codeBox);

        this.saveButton = Button.builder(Component.translatable("gui.wasmtest.editor.save"), button -> saveEditor())
                .bounds(this.editorX + 10, this.editorY + this.editorH - 28, 70, 18).build();
        this.saveButton.active = !this.editorReadOnly;
        this.addRenderableWidget(this.saveButton);

        this.closeButton = Button.builder(Component.translatable("gui.wasmtest.editor.close"), button -> closeEditor())
                .bounds(this.editorX + 86, this.editorY + this.editorH - 28, 70, 18).build();
        this.addRenderableWidget(this.closeButton);

        this.setInitialFocus(this.codeBox);
    }

    private void closeEditor() {
        if (!this.editorOpen) {
            return;
        }
        if (this.fileNameBox != null) {
            this.savedFileName = VirtualFileSystem.editorFileName(this.fileNameBox.getValue());
        }
        if (this.codeBox != null) {
            this.savedCode = this.codeBox.getValue();
        }
        if (this.fileNameBox != null) {
            this.removeWidget(this.fileNameBox);
            this.fileNameBox = null;
        }
        if (this.codeBox != null) {
            this.removeWidget(this.codeBox);
            this.codeBox = null;
        }
        if (this.saveButton != null) {
            this.removeWidget(this.saveButton);
            this.saveButton = null;
        }
        if (this.closeButton != null) {
            this.removeWidget(this.closeButton);
            this.closeButton = null;
        }
        this.editorOpen = false;
        this.editorReadOnly = false;
        this.editorStatus = "";
        this.setFocused((GuiEventListener) null);
    }

    private void saveEditor() {
        if (!this.editorOpen || this.fileNameBox == null || this.codeBox == null) {
            return;
        }
        if (this.editorReadOnly) {
            this.editorStatus = Component.translatable("gui.wasmtest.editor.readonly_binary").getString();
            this.editorStatusOk = false;
            return;
        }
        String normalized = VirtualFileSystem.editorFileName(this.fileNameBox.getValue());
        this.savedFileName = normalized;
        this.savedCode = this.codeBox.getValue();
        if (EditorLimits.utf8Length(this.savedCode) > EditorLimits.MAX_BYTES) {
            this.savedCode = EditorLimits.truncateUtf8(this.savedCode, EditorLimits.MAX_BYTES);
            this.updatingCodeBox = true;
            try {
                this.codeBox.setValue(this.savedCode);
            } finally {
                this.updatingCodeBox = false;
            }
            this.editorStatus = Component.translatable("gui.wasmtest.editor.limit_reached",
                    ModLang.formatBytes(EditorLimits.MAX_BYTES)).getString();
            this.editorStatusOk = false;
            return;
        }
        this.fileNameBox.setValue(normalized);
        this.editorStatus = Component.translatable("gui.wasmtest.editor.saving").getString();
        this.editorStatusOk = true;
        UUID transferId = UUID.randomUUID();
        for (TerminalSaveProgramPacket packet : TerminalSaveProgramPacket.split(
                this.menu.containerId, transferId, normalized, this.savedCode)) {
            ModNetwork.sendToServer(packet);
        }
    }

    private void drawEditorOverlay(GuiGraphics graphics) {
        graphics.fill(this.editorX - 2, this.editorY - 2, this.editorX + this.editorW + 2, this.editorY + this.editorH + 2, BORDER_COLOR);
        graphics.fill(this.editorX, this.editorY, this.editorX + this.editorW, this.editorY + this.editorH, 0xF4121A20);
        graphics.drawString(this.font, Component.translatable("gui.wasmtest.editor.title").getString(),
                this.editorX + 10, this.editorY + 8, TITLE_COLOR, false);
        graphics.drawString(this.font, Component.translatable("gui.wasmtest.editor.filename").getString(),
                this.editorX + 10, this.editorY + 28, DIM_COLOR, false);
        if (!this.editorStatus.isEmpty()) {
            graphics.drawString(this.font, this.editorStatus, this.editorX + 10, this.editorY + this.editorH - 46,
                    this.editorStatusOk ? ECHO_COLOR : ERROR_COLOR, false);
        }
        if (this.editorW > 340) {
            String runHint = Component.translatable("gui.wasmtest.editor.run_hint").getString();
            graphics.drawString(this.font, runHint, this.editorX + 166, this.editorY + this.editorH - 23, DIM_COLOR, false);
        }
    }

    /** Called on the client thread when the server reports an editor save result. */
    public void onEditorResult(boolean ok, String message) {
        if (this.editorOpen) {
            this.editorStatus = message == null ? "" : message;
            this.editorStatusOk = ok;
            if (ok && this.fileNameBox != null && this.codeBox != null) {
                this.savedFileName = VirtualFileSystem.editorFileName(this.fileNameBox.getValue());
                this.fileNameBox.setValue(this.savedFileName);
                this.savedCode = this.codeBox.getValue();
            }
        } else if (this.minecraft != null && this.minecraft.player != null) {
            this.minecraft.player.displayClientMessage(Component.literal(message == null ? "" : message), false);
        }
    }

    // ------------------------------------------------------------------
    // Raw input handling
    // ------------------------------------------------------------------

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (this.editorOpen) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE || keyCode == GLFW.GLFW_KEY_F4) {
                closeEditor();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_S && hasControlDown()) {
                saveEditor();
                return true;
            }
            // Keep the editor modal: swallow all keys the modal widgets did not consume.
            super.keyPressed(keyCode, scanCode, modifiers);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_F4) {
            openEditor();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_C && hasControlDown()) {
            if (hasShiftDown()) {
                copySelection();
            } else {
                ModNetwork.sendToServer(TerminalRawInputPacket.interrupt(this.menu.containerId));
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_V && hasControlDown()) {
            if (this.minecraft != null) {
                ModNetwork.sendToServer(TerminalRawInputPacket.paste(
                        this.menu.containerId, this.minecraft.keyboardHandler.getClipboard()));
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        ModNetwork.sendToServer(TerminalRawInputPacket.keyDown(
                this.menu.containerId, keyCode, scanCode, modifiers));
        return true;
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        if (this.editorOpen) {
            return this.getFocused() != null && this.getFocused().charTyped(codePoint, modifiers);
        }
        if (codePoint >= ' ' && codePoint != 127 && codePoint != 167) {
            ModNetwork.sendToServer(TerminalRawInputPacket.charEvent(
                    this.menu.containerId, (int) codePoint));
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.editorOpen) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        ClientTerminalState.State state = ClientTerminalState.get(this.casePos);
        if (button == 0 && state.powered()) {
            int[] cell = mouseToCell(mouseX, mouseY, false);
            if (cell != null) {
                this.selectionAnchorCol = cell[0];
                this.selectionAnchorRow = cell[1];
                this.selectionEndCol = cell[0];
                this.selectionEndRow = cell[1];
                this.draggingSelection = true;
                return true;
            }
        }
        clearSelection();
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (this.editorOpen) {
            return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
        }
        if (this.draggingSelection && button == 0) {
            int[] cell = mouseToCell(mouseX, mouseY, true);
            if (cell != null) {
                this.selectionEndCol = cell[0];
                this.selectionEndRow = cell[1];
            }
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (this.editorOpen) {
            return super.mouseReleased(mouseX, mouseY, button);
        }
        if (this.draggingSelection && button == 0) {
            int[] cell = mouseToCell(mouseX, mouseY, true);
            if (cell != null) {
                this.selectionEndCol = cell[0];
                this.selectionEndRow = cell[1];
            }
            this.draggingSelection = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (this.editorOpen) {
            return this.getChildAt(mouseX, mouseY)
                    .filter(child -> child.mouseScrolled(mouseX, mouseY, delta))
                    .isPresent();
        }
        ModNetwork.sendToServer(TerminalRawInputPacket.scroll(
                this.menu.containerId, (int) Math.round(delta)));
        return true;
    }

    @Override
    public void onClose() {
        if (this.minecraft != null && this.minecraft.player != null) {
            this.minecraft.player.closeContainer();
        }
        super.onClose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
