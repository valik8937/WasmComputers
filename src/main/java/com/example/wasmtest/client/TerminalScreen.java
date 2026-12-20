package com.example.wasmtest.client;

import com.example.wasmtest.computer.EditorLimits;
import com.example.wasmtest.computer.TerminalMenu;
import com.example.wasmtest.computer.VirtualFileSystem;
import com.example.wasmtest.i18n.ModLang;
import com.example.wasmtest.network.ModNetwork;
import com.example.wasmtest.network.TerminalInputPacket;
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
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * Full-screen WASM-OS terminal opened from a Monitor block. Contains a built-in text/WAT
 * editor (F4 or the {@code micro} shell command) that saves files into the computer's
 * mounted filesystems, mouse text selection with Ctrl+C clipboard copy, prompt history
 * and scrolling.
 */
public class TerminalScreen extends Screen implements MenuAccess<TerminalMenu> {
    private static final int BG_COLOR = 0xE80A0F13;
    private static final int BORDER_COLOR = 0xFF1A8F9E;
    private static final int SEPARATOR_COLOR = 0xFF1F343B;
    private static final int TEXT_COLOR = 0xFFE0E0E0;
    private static final int ECHO_COLOR = 0xFF7CFC9A;
    private static final int ERROR_COLOR = 0xFFFF6B6B;
    private static final int BUSY_COLOR = 0xFFFFD166;
    private static final int EDITOR_COLOR = 0xFF6FD6E0;
    private static final int DIM_COLOR = 0xFF8A949E;
    private static final int TITLE_COLOR = 0xFF7FE7F2;
    private static final int SELECTION_COLOR = 0x9950A0FF;
    private static final int MAX_INPUT_LENGTH = 300;
    private static final int MAX_HISTORY = 100;

    private final TerminalMenu menu;
    private final BlockPos casePos;

    private String input = "";
    private int cursor = 0;
    private int scrollOffset = 0;
    private int maxScroll = 0;
    private final List<String> history = new ArrayList<>();
    private int historyIndex = -1;
    private String historyDraft = "";

    private long cachedVersion = -1L;
    private int cachedWidth = -1;
    private List<WrappedLine> wrappedLines = List.of();
    private final int[] asciiWidths = new int[128];

    // Last rendered transcript layout, used to map mouse coordinates to characters.
    private int lastTextLeft;
    private int lastTextRight;
    private int lastTextTop;
    private int lastTextBottom;
    private int lastListStart;
    private int lastVisibleCount;
    private boolean draggingSelection;
    private int selectionAnchorLine = -1;
    private int selectionAnchorChar;
    private int selectionEndLine = -1;
    private int selectionEndChar;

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

    private record WrappedLine(String text, int color, int sourceLine) {
    }

    public TerminalScreen(TerminalMenu menu, Inventory inventory, Component title) {
        super(title);
        this.menu = menu;
        this.casePos = menu.getCasePos();
        Arrays.fill(this.asciiWidths, -1);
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
        int left = 14;
        int top = 10;
        int right = this.width - 14;
        int bottom = this.height - 10;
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

        // Footer
        int footerY = bottom - 16;
        graphics.fill(left + 6, footerY, right - 6, footerY + 1, SEPARATOR_COLOR);
        String hint = Component.translatable("gui.wasmtest.terminal.footer").getString();
        graphics.drawString(this.font, hint, left + 8, footerY + 5, DIM_COLOR, false);
        String storage = state.capacityBytes() > 0
                ? Component.translatable("gui.wasmtest.terminal.disk", state.usedBytes(), state.capacityBytes()).getString()
                : Component.translatable("gui.wasmtest.terminal.no_storage").getString();
        if (this.font.width(hint) + this.font.width(storage) + 20 < right - left) {
            graphics.drawString(this.font, storage, right - 8 - this.font.width(storage), footerY + 5, DIM_COLOR, false);
        }

        if (!state.powered()) {
            String off = Component.translatable("gui.wasmtest.terminal.off").getString();
            String offHint = Component.translatable("gui.wasmtest.terminal.off_hint").getString();
            int midX = (left + right) / 2;
            int midY = (top + bottom) / 2;
            graphics.drawCenteredString(this.font, off, midX, midY - 12, ERROR_COLOR);
            graphics.drawCenteredString(this.font, offHint, midX, midY + 2, DIM_COLOR);
            this.lastVisibleCount = 0;
            return;
        }

        int textLeft = left + 8;
        int textRight = right - 8;
        int textTop = top + 21;
        int promptY = footerY - 12;
        int textBottom = promptY - 4;
        int availableLines = Math.max(1, (textBottom - textTop) / 10);
        int textWidth = Math.max(20, textRight - textLeft);

        if (this.cachedVersion != state.version() || this.cachedWidth != textWidth) {
            rebuildWrapped(state.lines(), textWidth);
            this.cachedVersion = state.version();
            this.cachedWidth = textWidth;
            clearSelection();
        }
        this.maxScroll = Math.max(0, this.wrappedLines.size() - availableLines);
        this.scrollOffset = Mth.clamp(this.scrollOffset, 0, this.maxScroll);

        int start = Math.max(0, this.wrappedLines.size() - availableLines - this.scrollOffset);
        int visibleCount = Math.min(availableLines, Math.max(0, this.wrappedLines.size() - start));
        this.lastTextLeft = textLeft;
        this.lastTextRight = textRight;
        this.lastTextTop = textTop;
        this.lastTextBottom = textBottom;
        this.lastListStart = start;
        this.lastVisibleCount = visibleCount;

        int[] selection = orderedSelection();
        if (textBottom > textTop) {
            graphics.enableScissor(textLeft, textTop, textRight, textBottom);
            for (int i = 0; i < visibleCount; i++) {
                int lineIndex = start + i;
                WrappedLine line = this.wrappedLines.get(lineIndex);
                int y = textTop + i * 10;
                if (selection != null && lineIndex >= selection[0] && lineIndex <= selection[2]) {
                    String text = line.text();
                    int from = lineIndex == selection[0] ? Math.min(selection[1], text.length()) : 0;
                    int to = lineIndex == selection[2] ? Math.min(selection[3], text.length()) : text.length();
                    if (from < to) {
                        int x1 = textLeft + this.font.width(text.substring(0, from));
                        int x2 = textLeft + this.font.width(text.substring(0, to));
                        graphics.fill(x1, y - 1, x2, y + 9, SELECTION_COLOR);
                    }
                }
                graphics.drawString(this.font, line.text(), textLeft, y, line.color(), false);
            }
            graphics.disableScissor();
        }

        // Prompt line with the server-side working directory.
        String prompt = buildPrompt(state.cwd(), textRight - textLeft);
        int promptX = left + 8;
        int inputX = promptX + this.font.width(prompt);
        int inputWidth = Math.max(0, textRight - inputX);
        int visibleStart = 0;
        while (visibleStart < this.cursor
                && this.font.width(this.input.substring(visibleStart, this.cursor)) > inputWidth) {
            visibleStart++;
        }
        graphics.enableScissor(left + 6, promptY - 2, right - 6, promptY + 10);
        graphics.drawString(this.font, prompt, promptX, promptY, ECHO_COLOR, false);
        graphics.drawString(this.font, this.input.substring(visibleStart), inputX, promptY, TEXT_COLOR, false);
        int cursorX = inputX + this.font.width(this.input.substring(visibleStart, this.cursor));
        if ((System.currentTimeMillis() / 500L) % 2L == 0L) {
            graphics.fill(cursorX, promptY, cursorX + 1, promptY + 9, TITLE_COLOR);
        }
        graphics.disableScissor();
        if (state.busy()) {
            String busyText = Component.translatable("gui.wasmtest.terminal.running").getString();
            graphics.drawString(this.font, busyText, right - 8 - this.font.width(busyText), promptY, BUSY_COLOR, false);
        }
    }

    private String buildPrompt(String rawCwd, int availableWidth) {
        String cwd = rawCwd == null || rawCwd.isEmpty() ? "/" : rawCwd;
        String suffix = " > ";
        int maxPromptWidth = Math.max(40, availableWidth / 2);
        if (this.font.width(cwd + suffix) <= maxPromptWidth) {
            return cwd + suffix;
        }
        int ellipsisWidth = this.font.width("..." + suffix);
        int budget = Math.max(12, maxPromptWidth - ellipsisWidth);
        String tail = cwd;
        while (tail.length() > 1 && this.font.width(tail) > budget) {
            tail = tail.substring(1);
        }
        return "..." + tail + suffix;
    }

    private void rebuildWrapped(List<String> lines, int textWidth) {
        List<WrappedLine> result = new ArrayList<>();
        int width = Math.max(1, textWidth);
        for (int sourceLine = 0; sourceLine < lines.size(); sourceLine++) {
            String raw = lines.get(sourceLine);
            int color = lineColor(raw);
            if (raw.isEmpty()) {
                result.add(new WrappedLine("", color, sourceLine));
                continue;
            }
            int start = 0;
            while (start < raw.length()) {
                int end = start;
                int lineWidth = 0;
                while (end < raw.length()) {
                    int charWidth = charWidth(raw.charAt(end));
                    if (end > start && lineWidth + charWidth > width) {
                        break;
                    }
                    lineWidth += charWidth;
                    end++;
                }
                result.add(new WrappedLine(raw.substring(start, end), color, sourceLine));
                start = end;
            }
        }
        this.wrappedLines = result;
    }

    private int charWidth(char c) {
        if (c < 128) {
            int cached = this.asciiWidths[c];
            if (cached < 0) {
                cached = this.font.width(String.valueOf(c));
                this.asciiWidths[c] = cached;
            }
            return cached;
        }
        return this.font.width(String.valueOf(c));
    }

    private static int lineColor(String line) {
        if (line.startsWith("> ")) {
            return ECHO_COLOR;
        }
        if (line.startsWith("[error]")) {
            return ERROR_COLOR;
        }
        if (line.startsWith("[busy]")) {
            return BUSY_COLOR;
        }
        if (line.startsWith("[editor]")) {
            return EDITOR_COLOR;
        }
        return TEXT_COLOR;
    }

    // ------------------------------------------------------------------
    // Text selection and clipboard copy
    // ------------------------------------------------------------------

    private int[] orderedSelection() {
        if (this.selectionAnchorLine < 0 || this.selectionEndLine < 0 || this.wrappedLines.isEmpty()) {
            return null;
        }
        int line1 = this.selectionAnchorLine;
        int char1 = this.selectionAnchorChar;
        int line2 = this.selectionEndLine;
        int char2 = this.selectionEndChar;
        if (line1 > line2 || (line1 == line2 && char1 > char2)) {
            int tmpLine = line1;
            line1 = line2;
            line2 = tmpLine;
            int tmpChar = char1;
            char1 = char2;
            char2 = tmpChar;
        }
        line1 = Mth.clamp(line1, 0, this.wrappedLines.size() - 1);
        line2 = Mth.clamp(line2, 0, this.wrappedLines.size() - 1);
        char1 = Mth.clamp(char1, 0, this.wrappedLines.get(line1).text().length());
        char2 = Mth.clamp(char2, 0, this.wrappedLines.get(line2).text().length());
        if (line1 == line2 && char1 == char2) {
            return null;
        }
        return new int[]{line1, char1, line2, char2};
    }

    private void clearSelection() {
        this.selectionAnchorLine = -1;
        this.selectionAnchorChar = 0;
        this.selectionEndLine = -1;
        this.selectionEndChar = 0;
        this.draggingSelection = false;
    }

    private String selectedText() {
        int[] range = orderedSelection();
        if (range == null) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = range[0]; i <= range[2] && i < this.wrappedLines.size(); i++) {
            WrappedLine line = this.wrappedLines.get(i);
            String text = line.text();
            int from = i == range[0] ? range[1] : 0;
            int to = i == range[2] ? range[3] : text.length();
            from = Mth.clamp(from, 0, text.length());
            to = Mth.clamp(to, 0, text.length());
            if (from < to) {
                builder.append(text, from, to);
            }
            if (i < range[2]) {
                WrappedLine next = this.wrappedLines.get(Math.min(i + 1, this.wrappedLines.size() - 1));
                if (next.sourceLine() != line.sourceLine()) {
                    builder.append('\n');
                }
            }
        }
        return builder.toString();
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

    private boolean isInTranscript(double mouseX, double mouseY) {
        if (this.lastVisibleCount <= 0) {
            return false;
        }
        return mouseX >= this.lastTextLeft - 2 && mouseX <= this.lastTextRight + 2
                && mouseY >= this.lastTextTop
                && mouseY <= this.lastTextTop + this.lastVisibleCount * 10;
    }

    private int[] mouseToPosition(double mouseX, double mouseY, boolean clampToContent) {
        if (this.wrappedLines.isEmpty() || this.lastVisibleCount <= 0) {
            return null;
        }
        int first = this.lastListStart;
        int last = Math.min(this.wrappedLines.size() - 1, this.lastListStart + this.lastVisibleCount - 1);
        if (first > last) {
            return null;
        }
        if (!clampToContent) {
            if (mouseY < this.lastTextTop || mouseY >= this.lastTextTop + this.lastVisibleCount * 10.0D) {
                return null;
            }
        }
        int lineIndex;
        if (mouseY < this.lastTextTop) {
            lineIndex = first;
        } else {
            int offset = (int) ((mouseY - this.lastTextTop) / 10.0D);
            lineIndex = this.lastListStart + offset;
            if (lineIndex > last) {
                if (!clampToContent) {
                    return null;
                }
                lineIndex = last;
            }
        }
        lineIndex = Mth.clamp(lineIndex, first, last);
        WrappedLine line = this.wrappedLines.get(lineIndex);
        int length = line.text().length();
        int charIndex;
        if (mouseX <= this.lastTextLeft) {
            charIndex = 0;
        } else if (mouseX >= this.lastTextRight) {
            charIndex = length;
        } else {
            charIndex = charIndexAtX(line.text(), mouseX - this.lastTextLeft);
        }
        return new int[]{lineIndex, charIndex};
    }

    private int charIndexAtX(String text, double x) {
        double width = 0.0D;
        for (int i = 0; i < text.length(); i++) {
            int charWidth = charWidth(text.charAt(i));
            if (x < width + charWidth / 2.0D) {
                return i;
            }
            width += charWidth;
        }
        return text.length();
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
                // MultiLineEditBox has no editable toggle; revert any attempted edit so
                // binary info shown in the editor can never be saved over the file.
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
            // Binary files are displayed as read-only info; never overwrite them with text.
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
    // Input handling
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
            copySelection();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            submitInput();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_BACKSPACE) {
            if (this.cursor > 0 && !this.input.isEmpty()) {
                this.input = this.input.substring(0, this.cursor - 1) + this.input.substring(this.cursor);
                this.cursor--;
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_DELETE) {
            if (this.cursor < this.input.length()) {
                this.input = this.input.substring(0, this.cursor) + this.input.substring(this.cursor + 1);
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_LEFT) {
            this.cursor = hasControlDown() ? 0 : Math.max(0, this.cursor - 1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_RIGHT) {
            this.cursor = hasControlDown() ? this.input.length() : Math.min(this.input.length(), this.cursor + 1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_HOME) {
            this.cursor = 0;
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_END) {
            this.cursor = this.input.length();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_UP) {
            historyPrevious();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_DOWN) {
            historyNext();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_PAGE_UP) {
            this.scrollOffset = Math.min(this.maxScroll, this.scrollOffset + 8);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_PAGE_DOWN) {
            this.scrollOffset = Math.max(0, this.scrollOffset - 8);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_V && hasControlDown()) {
            if (this.minecraft != null) {
                insertInput(this.minecraft.keyboardHandler.getClipboard());
            }
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        if (this.editorOpen) {
            return this.getFocused() != null && this.getFocused().charTyped(codePoint, modifiers);
        }
        ClientTerminalState.State state = ClientTerminalState.get(this.casePos);
        if (!state.powered()) {
            return false;
        }
        if (codePoint >= ' ' && codePoint != 127 && codePoint != 167) {
            insertInput(String.valueOf(codePoint));
            return true;
        }
        return false;
    }

    private void insertInput(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        String cleaned = text.replace("\r", "").replace("\n", " ").replace("\t", " ")
                .replace("\u00a7", "").replaceAll("[\\x00-\\x1f\\x7f]", "");
        if (cleaned.isEmpty()) {
            return;
        }
        int room = MAX_INPUT_LENGTH - this.input.length();
        if (room <= 0) {
            return;
        }
        if (cleaned.length() > room) {
            cleaned = cleaned.substring(0, room);
        }
        this.input = this.input.substring(0, this.cursor) + cleaned + this.input.substring(this.cursor);
        this.cursor += cleaned.length();
    }

    private void submitInput() {
        ClientTerminalState.State state = ClientTerminalState.get(this.casePos);
        if (!state.powered()) {
            return;
        }
        String line = this.input.trim();
        if (!line.isEmpty()) {
            this.history.add(line);
            if (this.history.size() > MAX_HISTORY) {
                this.history.remove(0);
            }
        }
        this.historyIndex = -1;
        this.historyDraft = "";
        ModNetwork.sendToServer(new TerminalInputPacket(this.menu.containerId, this.input));
        this.input = "";
        this.cursor = 0;
        this.scrollOffset = 0;
    }

    private void historyPrevious() {
        if (this.history.isEmpty()) {
            return;
        }
        if (this.historyIndex == -1) {
            this.historyDraft = this.input;
            this.historyIndex = this.history.size() - 1;
        } else if (this.historyIndex > 0) {
            this.historyIndex--;
        }
        this.input = this.history.get(this.historyIndex);
        this.cursor = this.input.length();
    }

    private void historyNext() {
        if (this.historyIndex == -1) {
            return;
        }
        if (this.historyIndex < this.history.size() - 1) {
            this.historyIndex++;
            this.input = this.history.get(this.historyIndex);
        } else {
            this.historyIndex = -1;
            this.input = this.historyDraft;
        }
        this.cursor = this.input.length();
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.editorOpen) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        ClientTerminalState.State state = ClientTerminalState.get(this.casePos);
        if (button == 0 && state.powered() && isInTranscript(mouseX, mouseY)) {
            int[] position = mouseToPosition(mouseX, mouseY, false);
            if (position != null) {
                this.selectionAnchorLine = position[0];
                this.selectionAnchorChar = position[1];
                this.selectionEndLine = position[0];
                this.selectionEndChar = position[1];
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
            int[] position = mouseToPosition(mouseX, mouseY, true);
            if (position != null) {
                this.selectionEndLine = position[0];
                this.selectionEndChar = position[1];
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
            int[] position = mouseToPosition(mouseX, mouseY, true);
            if (position != null) {
                this.selectionEndLine = position[0];
                this.selectionEndChar = position[1];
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
        this.scrollOffset = Mth.clamp(this.scrollOffset + (int) Math.round(delta * 3.0D), 0, this.maxScroll);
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
