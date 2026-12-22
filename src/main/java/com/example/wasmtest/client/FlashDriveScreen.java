package com.example.wasmtest.client;

import com.example.wasmtest.computer.EditorLimits;
import com.example.wasmtest.computer.FlashDriveMenu;
import com.example.wasmtest.computer.VirtualFileSystem;
import com.example.wasmtest.i18n.ModLang;
import com.example.wasmtest.network.FlashDriveActionPacket;
import com.example.wasmtest.network.FlashDriveSyncPacket;
import com.example.wasmtest.network.FlashDriveUploadPacket;
import com.example.wasmtest.network.ModNetwork;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

/**
 * Full-screen file manager for a regular USB flash drive opened by right-clicking it in
 * hand. Supports folder navigation, creating text files/folders, editing, renaming,
 * deleting and OS drag-and-drop uploads (including binary files such as {@code .wasm}).
 */
public class FlashDriveScreen extends Screen implements MenuAccess<FlashDriveMenu> {
    private static final int BG_COLOR = 0xE80A0F13;
    private static final int PANEL_COLOR = 0xF4121A20;
    private static final int BORDER_COLOR = 0xFF1A8F9E;
    private static final int SEPARATOR_COLOR = 0xFF1F343B;
    private static final int TEXT_COLOR = 0xFFE0E0E0;
    private static final int TITLE_COLOR = 0xFF7FE7F2;
    private static final int DIR_COLOR = 0xFF7FE7F2;
    private static final int DIM_COLOR = 0xFF8A949E;
    private static final int ERROR_COLOR = 0xFFFF6B6B;
    private static final int OK_COLOR = 0xFF7CFC9A;
    private static final int SELECTION_COLOR = 0x553A7A8A;
    private static final int HOVER_COLOR = 0x242A4A55;
    private static final int ROW_HEIGHT = 11;
    private static final int MAX_DROP_FILES = 32;
    private static final int CHUNKS_PER_TICK = 8;
    private static final long UPLOAD_TIMEOUT_MILLIS = 10_000L;
    private static final long DOUBLE_CLICK_MILLIS = 300L;

    private final FlashDriveMenu menu;

    // Layout (recomputed on resize).
    private int left;
    private int right;
    private int top;
    private int bottom;
    private int listLeft;
    private int listRight;
    private int listTop;
    private int listBottom;
    private int visibleRows;

    // Directory state.
    private String currentPath = "/";
    private List<FlashDriveSyncPacket.Entry> entries = List.of();
    private List<Row> rows = List.of();
    private int usedBytes;
    private int capacityBytes;
    private String statusMessage = "";
    private boolean statusOk = true;
    private int selectedIndex = -1;
    private int scrollOffset;
    private long lastClickTime;
    private int lastClickRow = -1;
    private boolean listRequested;

    // Main toolbar widgets.
    private final List<Button> baseButtons = new ArrayList<>();
    private Button upButton;
    private Button openButton;
    private Button newFileButton;
    private Button newFolderButton;
    private Button renameButton;
    private Button deleteButton;
    private boolean baseButtonsShown;

    // Dialog overlay.
    private DialogMode dialogMode;
    private String dialogTargetPath = "";
    private String dialogInput = "";
    private String dialogError = "";
    private EditBox dialogEditBox;
    private Button dialogConfirmButton;
    private Button dialogCancelButton;
    private int dialogX;
    private int dialogY;
    private int dialogW;
    private int dialogH;

    // Editor overlay.
    private boolean editorOpen;
    private String editedPath;
    private String editorDirectory = "/";
    private String savedName = "new.txt";
    private String savedCode = "";
    private boolean editorReadOnly;
    private boolean updatingCodeBox;
    private boolean editorSavePending;
    private String editorStatus = "";
    private boolean editorStatusOk = true;
    private int editorGeneration;
    private EditBox editorNameBox;
    private MultiLineEditBox codeBox;
    private Button editorSaveButton;
    private Button editorCloseButton;
    private int editorX;
    private int editorY;
    private int editorW;
    private int editorH;

    // Paced chunked uploads.
    private final Deque<PendingUpload> uploadQueue = new ArrayDeque<>();
    private PendingUpload currentUpload;
    private PendingUpload awaitingUpload;
    private PendingUpload timedOutUpload;
    private long awaitingSince;

    private enum DialogMode {
        NEW_FILE,
        NEW_FOLDER,
        RENAME,
        DELETE
    }

    private record Row(String name, boolean directory, int size, String path, boolean parent) {
    }

    private static final class PendingUpload {
        final String path;
        final byte[] data;
        final boolean overwrite;
        final boolean editorSave;
        final int editorGeneration;
        final UUID transferId = UUID.randomUUID();
        final int chunkCount;
        int nextChunk;

        PendingUpload(String path, byte[] data, boolean overwrite, boolean editorSave, int editorGeneration) {
            this.path = path;
            this.data = data;
            this.overwrite = overwrite;
            this.editorSave = editorSave;
            this.editorGeneration = editorGeneration;
            this.chunkCount = FlashDriveUploadPacket.chunkCount(data.length);
        }
    }

    public FlashDriveScreen(FlashDriveMenu menu, Inventory inventory, Component title) {
        super(title);
        this.menu = menu;
    }

    @Override
    public FlashDriveMenu getMenu() {
        return this.menu;
    }

    @Override
    protected void init() {
        super.init();
        computeLayout();
        this.dialogEditBox = null;
        this.dialogConfirmButton = null;
        this.dialogCancelButton = null;
        this.editorNameBox = null;
        this.codeBox = null;
        this.editorSaveButton = null;
        this.editorCloseButton = null;
        this.baseButtons.clear();
        this.baseButtonsShown = false;
        buildBaseButtons();
        if (this.editorOpen) {
            buildEditorWidgets();
        } else if (this.dialogMode != null) {
            buildDialogWidgets();
        } else {
            showBaseButtons();
        }
        if (!this.listRequested) {
            this.listRequested = true;
            requestList("/");
        }
    }

    private void computeLayout() {
        this.left = 12;
        this.right = this.width - 12;
        this.top = 8;
        this.bottom = this.height - 8;
        this.listLeft = this.left + 6;
        this.listRight = this.right - 6;
        int toolbarY = this.top + 16;
        this.listTop = toolbarY + 18 + 14;
        this.listBottom = this.bottom - 24;
        this.visibleRows = Math.max(1, (this.listBottom - this.listTop) / ROW_HEIGHT);
    }

    // ------------------------------------------------------------------
    // Main toolbar
    // ------------------------------------------------------------------

    private void buildBaseButtons() {
        int toolbarY = this.top + 16;
        int inner = this.right - this.left - 12;
        int gap = 3;
        int bw = Math.max(30, Math.min(90, (inner - gap * 5) / 6));
        int total = bw * 6 + gap * 5;
        int x = this.left + 6 + Math.max(0, (inner - total) / 2);
        this.upButton = registerBaseButton("gui.wasmtest.flash.up", x, toolbarY, bw, 18,
                b -> navigate(VirtualFileSystem.dirname(this.currentPath)));
        x += bw + gap;
        this.openButton = registerBaseButton("gui.wasmtest.flash.open", x, toolbarY, bw, 18,
                b -> openSelected());
        x += bw + gap;
        this.newFileButton = registerBaseButton("gui.wasmtest.flash.new_file", x, toolbarY, bw, 18,
                b -> openDialog(DialogMode.NEW_FILE, this.currentPath, "new.txt"));
        x += bw + gap;
        this.newFolderButton = registerBaseButton("gui.wasmtest.flash.new_folder", x, toolbarY, bw, 18,
                b -> openDialog(DialogMode.NEW_FOLDER, this.currentPath, "new_folder"));
        x += bw + gap;
        this.renameButton = registerBaseButton("gui.wasmtest.flash.rename", x, toolbarY, bw, 18, b -> {
            Row row = selectedRow();
            if (row != null && !row.parent()) {
                openDialog(DialogMode.RENAME, row.path(), row.name());
            }
        });
        x += bw + gap;
        this.deleteButton = registerBaseButton("gui.wasmtest.flash.delete", x, toolbarY, bw, 18, b -> {
            Row row = selectedRow();
            if (row != null && !row.parent()) {
                openDialog(DialogMode.DELETE, row.path(), "");
            }
        });
        updateBaseButtons();
    }

    private Button registerBaseButton(String translationKey, int x, int y, int w, int h, Button.OnPress press) {
        Button button = Button.builder(Component.translatable(translationKey), press)
                .bounds(x, y, w, h).build();
        this.baseButtons.add(button);
        return button;
    }

    private void showBaseButtons() {
        if (this.baseButtonsShown) {
            return;
        }
        for (Button button : this.baseButtons) {
            this.addRenderableWidget(button);
        }
        this.baseButtonsShown = true;
        updateBaseButtons();
    }

    private void hideBaseButtons() {
        if (!this.baseButtonsShown) {
            return;
        }
        for (Button button : this.baseButtons) {
            this.removeWidget(button);
        }
        this.baseButtonsShown = false;
    }

    private void updateBaseButtons() {
        Row row = selectedRow();
        boolean mainOpen = !this.editorOpen && this.dialogMode == null;
        boolean hasSelection = row != null;
        boolean editable = hasSelection && !row.parent();
        if (this.upButton != null) {
            this.upButton.active = mainOpen && !"/".equals(this.currentPath);
        }
        if (this.openButton != null) {
            this.openButton.active = mainOpen && hasSelection;
        }
        if (this.newFileButton != null) {
            this.newFileButton.active = mainOpen;
        }
        if (this.newFolderButton != null) {
            this.newFolderButton.active = mainOpen;
        }
        if (this.renameButton != null) {
            this.renameButton.active = mainOpen && editable;
        }
        if (this.deleteButton != null) {
            this.deleteButton.active = mainOpen && editable;
        }
    }

    // ------------------------------------------------------------------
    // Directory state
    // ------------------------------------------------------------------

    private Row selectedRow() {
        if (this.selectedIndex < 0 || this.selectedIndex >= this.rows.size()) {
            return null;
        }
        return this.rows.get(this.selectedIndex);
    }

    private void rebuildRows() {
        List<Row> next = new ArrayList<>(this.entries.size() + 1);
        if (!"/".equals(this.currentPath)) {
            next.add(new Row("..", true, 0, VirtualFileSystem.dirname(this.currentPath), true));
        }
        for (FlashDriveSyncPacket.Entry entry : this.entries) {
            if (entry == null || entry.name() == null || entry.name().isEmpty()) {
                continue;
            }
            next.add(new Row(entry.name(), entry.directory(), entry.size(),
                    VirtualFileSystem.childPath(this.currentPath, entry.name()), false));
        }
        this.rows = next;
        if (this.selectedIndex >= this.rows.size()) {
            this.selectedIndex = this.rows.size() - 1;
        }
        int maxScroll = Math.max(0, this.rows.size() - this.visibleRows);
        this.scrollOffset = Mth.clamp(this.scrollOffset, 0, maxScroll);
    }

    private void ensureSelectionVisible() {
        if (this.selectedIndex < 0) {
            return;
        }
        if (this.selectedIndex < this.scrollOffset) {
            this.scrollOffset = this.selectedIndex;
        } else if (this.selectedIndex >= this.scrollOffset + this.visibleRows) {
            this.scrollOffset = this.selectedIndex - this.visibleRows + 1;
        }
        int maxScroll = Math.max(0, this.rows.size() - this.visibleRows);
        this.scrollOffset = Mth.clamp(this.scrollOffset, 0, maxScroll);
    }

    private void moveSelection(int delta) {
        if (this.rows.isEmpty()) {
            this.selectedIndex = -1;
            updateBaseButtons();
            return;
        }
        if (this.selectedIndex < 0) {
            this.selectedIndex = delta > 0 ? 0 : this.rows.size() - 1;
        } else {
            this.selectedIndex = Mth.clamp(this.selectedIndex + delta, 0, this.rows.size() - 1);
        }
        ensureSelectionVisible();
        updateBaseButtons();
    }

    private void requestList(String path) {
        sendAction(FlashDriveActionPacket.list(this.menu.containerId, VirtualFileSystem.normalizePath(path)));
    }

    private void navigate(String path) {
        requestList(path);
    }

    private void openSelected() {
        Row row = selectedRow();
        if (row == null) {
            return;
        }
        if (row.directory()) {
            navigate(row.path());
            return;
        }
        setStatus(true, Component.translatable("gui.wasmtest.flash.opening", row.name()).getString());
        sendAction(FlashDriveActionPacket.readFile(this.menu.containerId, row.path()));
    }

    private void sendAction(FlashDriveActionPacket packet) {
        ModNetwork.sendToServer(packet);
    }

    private void setStatus(boolean ok, String message) {
        this.statusOk = ok;
        this.statusMessage = message == null ? "" : message;
    }

    public void onSync(FlashDriveSyncPacket packet) {
        if (packet.containerId() != this.menu.containerId) {
            return;
        }
        String previousPath = this.currentPath;
        Row previousSelection = selectedRow();
        String selectedName = previousSelection == null ? null : previousSelection.name();
        this.currentPath = VirtualFileSystem.normalizePath(packet.path());
        this.entries = packet.entries();
        this.usedBytes = Math.max(0, packet.usedBytes());
        this.capacityBytes = Math.max(0, packet.capacityBytes());
        rebuildRows();
        if (!this.currentPath.equals(previousPath)) {
            this.selectedIndex = -1;
            this.scrollOffset = 0;
        } else {
            this.selectedIndex = -1;
            if (selectedName != null) {
                for (int i = 0; i < this.rows.size(); i++) {
                    if (this.rows.get(i).name().equals(selectedName)) {
                        this.selectedIndex = i;
                        break;
                    }
                }
            }
            ensureSelectionVisible();
        }
        if (!packet.message().isEmpty()) {
            setStatus(packet.ok(), packet.message());
        } else if (!packet.ok()) {
            setStatus(false, Component.translatable("gui.wasmtest.flash.error").getString());
        }

        PendingUpload matchedUpload = null;
        if (packet.uploadResult()) {
            if (this.awaitingUpload != null && this.awaitingUpload.transferId.equals(packet.transferId())) {
                matchedUpload = this.awaitingUpload;
                this.awaitingUpload = null;
            } else if (this.timedOutUpload != null && this.timedOutUpload.transferId.equals(packet.transferId())) {
                matchedUpload = this.timedOutUpload;
                this.timedOutUpload = null;
            }
        }
        if (matchedUpload != null && matchedUpload.editorSave && this.editorOpen
                && matchedUpload.editorGeneration == this.editorGeneration) {
            this.editorSavePending = false;
            this.editorStatus = packet.message().isEmpty()
                    ? Component.translatable(packet.ok()
                            ? "gui.wasmtest.flash.saved"
                            : "gui.wasmtest.flash.error").getString()
                    : packet.message();
            this.editorStatusOk = packet.ok();
            if (packet.ok() && !packet.savedPath().isEmpty()) {
                String saved = VirtualFileSystem.normalizePath(packet.savedPath());
                this.editedPath = saved;
                this.editorDirectory = VirtualFileSystem.dirname(saved);
                this.savedName = VirtualFileSystem.basename(saved);
                if (this.editorNameBox != null) {
                    this.editorNameBox.setValue(this.savedName);
                }
            }
            refreshEditorControls();
        }
        updateBaseButtons();
    }

    public void onOpenEditor(String path, String content, boolean readOnly) {
        if (this.dialogMode != null) {
            closeDialog();
        }
        removeEditorWidgets();
        hideBaseButtons();
        String normalized = VirtualFileSystem.normalizePath(path);
        this.editedPath = normalized;
        this.editorDirectory = VirtualFileSystem.dirname(normalized);
        this.savedName = VirtualFileSystem.basename(normalized);
        String safe = content == null ? "" : content;
        if (EditorLimits.utf8Length(safe) > EditorLimits.MAX_BYTES) {
            safe = EditorLimits.truncateUtf8(safe, EditorLimits.MAX_BYTES);
        }
        this.savedCode = safe;
        this.editorReadOnly = readOnly;
        this.editorOpen = true;
        this.editorSavePending = false;
        this.editorGeneration++;
        this.editorStatus = readOnly
                ? Component.translatable("gui.wasmtest.editor.readonly_binary").getString()
                : "";
        this.editorStatusOk = !readOnly;
        buildEditorWidgets();
    }

    private void openNewEditor(String name) {
        removeEditorWidgets();
        hideBaseButtons();
        this.editedPath = null;
        this.editorDirectory = this.currentPath;
        this.savedName = name;
        this.savedCode = "";
        this.editorReadOnly = false;
        this.editorOpen = true;
        this.editorSavePending = false;
        this.editorGeneration++;
        this.editorStatus = "";
        this.editorStatusOk = true;
        buildEditorWidgets();
    }

    // ------------------------------------------------------------------
    // Dialog overlay
    // ------------------------------------------------------------------

    private void openDialog(DialogMode mode, String targetPath, String initialName) {
        removeDialogWidgets();
        this.dialogMode = mode;
        this.dialogTargetPath = targetPath == null ? "" : targetPath;
        this.dialogInput = initialName == null ? "" : initialName;
        this.dialogError = "";
        hideBaseButtons();
        buildDialogWidgets();
        if (this.dialogEditBox != null) {
            this.dialogEditBox.setValue(this.dialogInput);
            this.dialogEditBox.setCursorPosition(this.dialogEditBox.getValue().length());
            this.dialogEditBox.setHighlightPos(this.dialogEditBox.getValue().length());
        }
    }

    private void buildDialogWidgets() {
        if (this.dialogMode == null) {
            return;
        }
        boolean needsInput = this.dialogMode != DialogMode.DELETE;
        this.dialogW = Math.min(300, Math.max(180, this.width - 24));
        this.dialogH = needsInput ? 104 : 82;
        this.dialogX = (this.width - this.dialogW) / 2;
        this.dialogY = (this.height - this.dialogH) / 2;
        int btnW = 78;
        int btnH = 18;
        int gap = 6;
        int btnY = this.dialogY + this.dialogH - 26;
        if (needsInput) {
            this.dialogEditBox = new EditBox(this.font, this.dialogX + 10, this.dialogY + 40,
                    this.dialogW - 20, 16, Component.translatable(dialogTitleKey()));
            this.dialogEditBox.setMaxLength(VirtualFileSystem.MAX_NAME_LENGTH);
            this.dialogEditBox.setHint(Component.translatable("gui.wasmtest.flash.name_hint"));
            this.dialogEditBox.setResponder(value -> {
                this.dialogInput = value == null ? "" : value;
                this.dialogError = "";
            });
            this.dialogEditBox.setValue(this.dialogInput);
            this.addRenderableWidget(this.dialogEditBox);
        }
        this.dialogConfirmButton = Button.builder(Component.translatable(dialogConfirmKey()),
                        b -> confirmDialog())
                .bounds(this.dialogX + this.dialogW - btnW * 2 - gap - 10, btnY, btnW, btnH).build();
        this.dialogCancelButton = Button.builder(Component.translatable("gui.wasmtest.flash.cancel"),
                        b -> closeDialog())
                .bounds(this.dialogX + this.dialogW - btnW - 10, btnY, btnW, btnH).build();
        this.addRenderableWidget(this.dialogConfirmButton);
        this.addRenderableWidget(this.dialogCancelButton);
        this.setInitialFocus(needsInput ? this.dialogEditBox : this.dialogConfirmButton);
    }

    private void removeDialogWidgets() {
        if (this.dialogEditBox != null) {
            this.removeWidget(this.dialogEditBox);
            this.dialogEditBox = null;
        }
        if (this.dialogConfirmButton != null) {
            this.removeWidget(this.dialogConfirmButton);
            this.dialogConfirmButton = null;
        }
        if (this.dialogCancelButton != null) {
            this.removeWidget(this.dialogCancelButton);
            this.dialogCancelButton = null;
        }
    }

    private void closeDialog() {
        if (this.dialogMode == null) {
            return;
        }
        removeDialogWidgets();
        this.dialogMode = null;
        this.dialogTargetPath = "";
        this.dialogInput = "";
        this.dialogError = "";
        this.setFocused((GuiEventListener) null);
        if (!this.editorOpen) {
            showBaseButtons();
        }
    }

    private String dialogTitleKey() {
        if (this.dialogMode == null) {
            return "gui.wasmtest.flash.dialog.new_file";
        }
        return switch (this.dialogMode) {
            case NEW_FILE -> "gui.wasmtest.flash.dialog.new_file";
            case NEW_FOLDER -> "gui.wasmtest.flash.dialog.new_folder";
            case RENAME -> "gui.wasmtest.flash.dialog.rename";
            case DELETE -> "gui.wasmtest.flash.dialog.delete";
        };
    }

    private String dialogConfirmKey() {
        if (this.dialogMode == null) {
            return "gui.wasmtest.flash.ok";
        }
        return switch (this.dialogMode) {
            case NEW_FILE, NEW_FOLDER -> "gui.wasmtest.flash.create";
            case RENAME -> "gui.wasmtest.flash.rename";
            case DELETE -> "gui.wasmtest.flash.delete";
        };
    }

    private void confirmDialog() {
        if (this.dialogMode == null) {
            return;
        }
        if (this.dialogMode == DialogMode.DELETE) {
            String target = this.dialogTargetPath;
            closeDialog();
            if (!target.isEmpty()) {
                sendAction(FlashDriveActionPacket.delete(this.menu.containerId, target, true));
            }
            return;
        }
        String raw = this.dialogEditBox != null ? this.dialogEditBox.getValue() : "";
        String name = raw == null ? "" : raw.trim();
        if (!VirtualFileSystem.isValidName(name)) {
            this.dialogError = Component.translatable("gui.wasmtest.flash.invalid_name",
                    VirtualFileSystem.MAX_NAME_LENGTH).getString();
            return;
        }
        DialogMode mode = this.dialogMode;
        String target = this.dialogTargetPath;
        closeDialog();
        switch (mode) {
            case NEW_FILE -> openNewEditor(name);
            case NEW_FOLDER -> sendAction(FlashDriveActionPacket.createDir(this.menu.containerId, this.currentPath, name));
            case RENAME -> {
                if (!target.isEmpty()) {
                    sendAction(FlashDriveActionPacket.rename(this.menu.containerId, target, name));
                }
            }
            default -> {
            }
        }
    }

    // ------------------------------------------------------------------
    // Editor overlay
    // ------------------------------------------------------------------

    private void buildEditorWidgets() {
        this.editorW = Math.max(260, Math.min(480, this.width - 24));
        this.editorH = Math.max(170, Math.min(320, this.height - 24));
        this.editorX = (this.width - this.editorW) / 2;
        this.editorY = (this.height - this.editorH) / 2;

        this.editorNameBox = new EditBox(this.font, this.editorX + 68, this.editorY + 20,
                this.editorW - 78, 16, Component.translatable("gui.wasmtest.flash.name_label"));
        this.editorNameBox.setMaxLength(VirtualFileSystem.MAX_NAME_LENGTH);
        this.editorNameBox.setValue(this.savedName);
        this.editorNameBox.setHint(Component.translatable("gui.wasmtest.flash.name_hint"));
        this.editorNameBox.setResponder(value -> this.savedName = value == null ? "" : value);
        this.editorNameBox.setEditable(!this.editorReadOnly && !this.editorSavePending);
        this.addRenderableWidget(this.editorNameBox);

        int codeHeight = Math.max(50, this.editorH - 78);
        this.codeBox = new MultiLineEditBox(this.font, this.editorX + 10, this.editorY + 40,
                this.editorW - 20, codeHeight,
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

        int buttonsY = this.editorY + this.editorH - 22;
        this.editorSaveButton = Button.builder(Component.translatable("gui.wasmtest.editor.save"),
                        b -> saveEditor())
                .bounds(this.editorX + 10, buttonsY, 70, 16).build();
        this.addRenderableWidget(this.editorSaveButton);
        this.editorCloseButton = Button.builder(Component.translatable("gui.wasmtest.editor.close"),
                        b -> closeEditor())
                .bounds(this.editorX + 86, buttonsY, 70, 16).build();
        this.addRenderableWidget(this.editorCloseButton);
        refreshEditorControls();
        this.setInitialFocus(this.codeBox);
    }

    private void refreshEditorControls() {
        if (this.editorSaveButton != null) {
            this.editorSaveButton.active = !this.editorReadOnly && !this.editorSavePending;
        }
        if (this.editorNameBox != null) {
            this.editorNameBox.setEditable(!this.editorReadOnly && !this.editorSavePending);
        }
    }

    private void removeEditorWidgets() {
        if (this.editorNameBox != null) {
            this.removeWidget(this.editorNameBox);
            this.editorNameBox = null;
        }
        if (this.codeBox != null) {
            this.removeWidget(this.codeBox);
            this.codeBox = null;
        }
        if (this.editorSaveButton != null) {
            this.removeWidget(this.editorSaveButton);
            this.editorSaveButton = null;
        }
        if (this.editorCloseButton != null) {
            this.removeWidget(this.editorCloseButton);
            this.editorCloseButton = null;
        }
    }

    private void closeEditor() {
        if (!this.editorOpen) {
            return;
        }
        removeEditorWidgets();
        this.editorOpen = false;
        this.editorReadOnly = false;
        this.editorSavePending = false;
        this.editorStatus = "";
        this.editorGeneration++;
        this.setFocused((GuiEventListener) null);
        if (this.dialogMode == null) {
            showBaseButtons();
        }
    }

    private boolean entryExists(String name) {
        for (FlashDriveSyncPacket.Entry entry : this.entries) {
            if (entry != null && name.equals(entry.name())) {
                return true;
            }
        }
        return false;
    }

    private void saveEditor() {
        if (!this.editorOpen || this.codeBox == null || this.editorNameBox == null
                || this.editorReadOnly || this.editorSavePending) {
            return;
        }
        String name = this.editorNameBox.getValue() == null ? "" : this.editorNameBox.getValue().trim();
        this.savedName = name;
        if (!VirtualFileSystem.isValidName(name)) {
            this.editorStatus = Component.translatable("gui.wasmtest.flash.invalid_name",
                    VirtualFileSystem.MAX_NAME_LENGTH).getString();
            this.editorStatusOk = false;
            return;
        }
        String target = VirtualFileSystem.childPath(this.editorDirectory, name);
        boolean overwrite = this.editedPath != null && this.editedPath.equals(target);
        if (!overwrite && this.editorDirectory.equals(this.currentPath) && entryExists(name)) {
            this.editorStatus = Component.translatable("gui.wasmtest.flash.file_exists").getString();
            this.editorStatusOk = false;
            return;
        }
        String code = this.codeBox.getValue();
        this.savedCode = code;
        if (EditorLimits.utf8Length(code) > EditorLimits.MAX_BYTES) {
            this.savedCode = EditorLimits.truncateUtf8(code, EditorLimits.MAX_BYTES);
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
        byte[] bytes = code.getBytes(StandardCharsets.UTF_8);
        this.editorStatus = Component.translatable("gui.wasmtest.editor.saving").getString();
        this.editorStatusOk = true;
        this.editorSavePending = true;
        refreshEditorControls();
        this.uploadQueue.addLast(new PendingUpload(target, bytes, overwrite, true, this.editorGeneration));
    }

    // ------------------------------------------------------------------
    // Drag-and-drop uploads
    // ------------------------------------------------------------------

    @Override
    public void onFilesDrop(List<Path> paths) {
        if (paths == null || paths.isEmpty()) {
            return;
        }
        if (this.editorOpen || this.dialogMode != null) {
            setStatus(false, Component.translatable("gui.wasmtest.flash.upload_busy").getString());
            return;
        }
        long capacity = this.capacityBytes > 0 ? this.capacityBytes : VirtualFileSystem.FLASH_CAPACITY;
        long reserved = 0L;
        for (PendingUpload pending : this.uploadQueue) {
            reserved += pending.data.length;
        }
        if (this.currentUpload != null) {
            reserved += this.currentUpload.data.length;
        }
        if (this.awaitingUpload != null) {
            reserved += this.awaitingUpload.data.length;
        }
        long available = Math.max(0L, capacity - this.usedBytes - reserved);
        long planned = 0L;
        int accepted = 0;
        int skipped = 0;
        for (Path path : paths) {
            if (path == null) {
                skipped++;
                continue;
            }
            if (accepted >= MAX_DROP_FILES) {
                skipped++;
                continue;
            }
            byte[] data;
            try {
                if (!Files.isRegularFile(path)) {
                    skipped++;
                    continue;
                }
                long size = Files.size(path);
                if (size < 0 || size > VirtualFileSystem.MAX_FILE_SIZE || size > capacity
                        || size > available - planned) {
                    skipped++;
                    continue;
                }
                data = Files.readAllBytes(path);
            } catch (IOException | SecurityException e) {
                skipped++;
                continue;
            }
            if (data.length > VirtualFileSystem.MAX_FILE_SIZE || data.length > capacity
                    || data.length > available - planned) {
                skipped++;
                continue;
            }
            String rawName = path.getFileName() == null ? "file" : path.getFileName().toString();
            String name = VirtualFileSystem.sanitizeName(rawName);
            String target = VirtualFileSystem.childPath(this.currentPath, name);
            this.uploadQueue.addLast(new PendingUpload(target, data, false, false, 0));
            planned += data.length;
            accepted++;
        }
        if (accepted > 0) {
            String message = Component.translatable("gui.wasmtest.flash.upload_queued", accepted).getString();
            if (skipped > 0) {
                message = message + " " + Component.translatable("gui.wasmtest.flash.upload_skipped", skipped).getString();
            }
            setStatus(true, message);
        } else if (skipped > 0) {
            setStatus(false, Component.translatable("gui.wasmtest.flash.upload_none", skipped).getString());
        }
    }

    @Override
    public void tick() {
        super.tick();
        long now = System.currentTimeMillis();
        if (this.awaitingUpload != null) {
            if (now - this.awaitingSince <= UPLOAD_TIMEOUT_MILLIS) {
                return;
            }
            PendingUpload timedOut = this.awaitingUpload;
            this.awaitingUpload = null;
            this.timedOutUpload = timedOut;
            String timeout = Component.translatable("gui.wasmtest.flash.upload_timeout").getString();
            setStatus(false, timeout);
            if (timedOut.editorSave && this.editorOpen && timedOut.editorGeneration == this.editorGeneration) {
                this.editorSavePending = false;
                this.editorStatus = timeout;
                this.editorStatusOk = false;
                refreshEditorControls();
            }
        }
        if (this.currentUpload == null && !this.uploadQueue.isEmpty()) {
            this.currentUpload = this.uploadQueue.pollFirst();
        }
        if (this.currentUpload != null) {
            int sent = 0;
            while (sent < CHUNKS_PER_TICK && this.currentUpload.nextChunk < this.currentUpload.chunkCount) {
                int index = this.currentUpload.nextChunk++;
                byte[] chunk = FlashDriveUploadPacket.slice(this.currentUpload.data, index);
                ModNetwork.sendToServer(new FlashDriveUploadPacket(
                        this.menu.containerId,
                        this.currentUpload.transferId,
                        this.currentUpload.path,
                        this.currentUpload.overwrite,
                        index,
                        this.currentUpload.chunkCount,
                        this.currentUpload.data.length,
                        chunk));
                sent++;
            }
            if (this.currentUpload.nextChunk >= this.currentUpload.chunkCount) {
                this.awaitingUpload = this.currentUpload;
                this.awaitingSince = now;
                this.currentUpload = null;
            }
        }
        updateBaseButtons();
    }

    private String uploadProgressText() {
        PendingUpload task = this.currentUpload != null ? this.currentUpload : this.awaitingUpload;
        if (task == null) {
            return null;
        }
        int sentChunks = task == this.awaitingUpload ? task.chunkCount : task.nextChunk;
        int percent = task.chunkCount <= 0 ? 100 : Math.min(100, sentChunks * 100 / task.chunkCount);
        String name = VirtualFileSystem.basename(task.path);
        return Component.translatable("gui.wasmtest.flash.uploading", name, percent).getString();
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics);
        drawBase(graphics, mouseX, mouseY);
        if (this.editorOpen) {
            drawEditorPanel(graphics);
        } else if (this.dialogMode != null) {
            drawDialogPanel(graphics);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private void drawBase(GuiGraphics graphics, int mouseX, int mouseY) {
        graphics.fill(this.left, this.top, this.right, this.bottom, BG_COLOR);
        graphics.fill(this.left, this.top, this.right, this.top + 1, BORDER_COLOR);
        graphics.fill(this.left, this.bottom - 1, this.right, this.bottom, BORDER_COLOR);
        graphics.fill(this.left, this.top, this.left + 1, this.bottom, BORDER_COLOR);
        graphics.fill(this.right - 1, this.top, this.right, this.bottom, BORDER_COLOR);

        String title = this.title.getString();
        graphics.drawString(this.font, title, this.left + 8, this.top + 4, TITLE_COLOR, false);
        String capacity = Component.translatable("gui.wasmtest.flash.capacity",
                ModLang.formatBytes(this.usedBytes),
                ModLang.formatBytes(this.capacityBytes > 0 ? this.capacityBytes : VirtualFileSystem.FLASH_CAPACITY))
                .getString();
        graphics.drawString(this.font, capacity,
                this.right - 8 - this.font.width(capacity), this.top + 4, DIM_COLOR, false);
        graphics.fill(this.left + 6, this.top + 14, this.right - 6, this.top + 15, SEPARATOR_COLOR);

        graphics.drawString(this.font, trimToWidth(this.currentPath, this.right - this.left - 16),
                this.left + 8, this.listTop - 11, DIR_COLOR, false);

        graphics.fill(this.listLeft, this.listTop, this.listRight, this.listBottom, 0x40141E25);
        if (this.rows.isEmpty()) {
            String empty = Component.translatable("gui.wasmtest.flash.empty").getString();
            String hint = Component.translatable("gui.wasmtest.flash.drop_hint").getString();
            int centerX = (this.listLeft + this.listRight) / 2;
            int centerY = this.listTop + Math.max(12, (this.listBottom - this.listTop) / 2 - 8);
            graphics.drawCenteredString(this.font, empty, centerX, centerY, DIM_COLOR);
            graphics.drawCenteredString(this.font, hint, centerX, centerY + 12, DIM_COLOR);
        } else {
            int end = Math.min(this.rows.size(), this.scrollOffset + this.visibleRows);
            for (int i = this.scrollOffset; i < end; i++) {
                Row row = this.rows.get(i);
                int y = this.listTop + (i - this.scrollOffset) * ROW_HEIGHT;
                boolean hovered = mouseX >= this.listLeft && mouseX < this.listRight
                        && mouseY >= y && mouseY < y + ROW_HEIGHT;
                if (i == this.selectedIndex) {
                    graphics.fill(this.listLeft, y - 1, this.listRight, y + ROW_HEIGHT - 1, SELECTION_COLOR);
                } else if (hovered) {
                    graphics.fill(this.listLeft, y - 1, this.listRight, y + ROW_HEIGHT - 1, HOVER_COLOR);
                }
                int nameColor = row.directory() ? DIR_COLOR : TEXT_COLOR;
                String display = row.parent() ? ".." : (row.directory() ? row.name() + "/" : row.name());
                display = trimToWidth(display, this.listRight - this.listLeft - 68);
                graphics.drawString(this.font, display, this.listLeft + 3, y, nameColor, false);
                String rightText = "";
                if (!row.parent()) {
                    rightText = row.directory()
                            ? Component.translatable("gui.wasmtest.flash.dir").getString()
                            : ModLang.formatBytes(row.size());
                }
                if (!rightText.isEmpty()) {
                    graphics.drawString(this.font, rightText,
                            this.listRight - 4 - this.font.width(rightText), y, DIM_COLOR, false);
                }
            }
            if (this.rows.size() > this.visibleRows) {
                int trackH = this.listBottom - this.listTop;
                int barH = Math.max(10, trackH * this.visibleRows / this.rows.size());
                int maxScroll = Math.max(1, this.rows.size() - this.visibleRows);
                int barY = this.listTop + (trackH - barH) * this.scrollOffset / maxScroll;
                graphics.fill(this.listRight - 3, this.listTop, this.listRight - 1, this.listBottom, 0x552A4A55);
                graphics.fill(this.listRight - 3, barY, this.listRight - 1, barY + barH, BORDER_COLOR);
            }
        }

        int footerTop = this.bottom - 23;
        graphics.fill(this.left + 6, footerTop, this.right - 6, footerTop + 1, SEPARATOR_COLOR);
        String progress = uploadProgressText();
        if (progress != null) {
            graphics.drawString(this.font, trimToWidth(progress, this.right - this.left - 16),
                    this.left + 8, footerTop + 4, TITLE_COLOR, false);
        } else if (!this.statusMessage.isEmpty()) {
            graphics.drawString(this.font, trimToWidth(this.statusMessage, this.right - this.left - 16),
                    this.left + 8, footerTop + 4, this.statusOk ? OK_COLOR : ERROR_COLOR, false);
        }
        String hint = Component.translatable("gui.wasmtest.flash.footer").getString();
        graphics.drawString(this.font, trimToWidth(hint, this.right - this.left - 16),
                this.left + 8, footerTop + 14, DIM_COLOR, false);
    }

    private void drawEditorPanel(GuiGraphics graphics) {
        graphics.fill(0, 0, this.width, this.height, 0x99000000);
        graphics.fill(this.editorX - 2, this.editorY - 2, this.editorX + this.editorW + 2,
                this.editorY + this.editorH + 2, BORDER_COLOR);
        graphics.fill(this.editorX, this.editorY, this.editorX + this.editorW,
                this.editorY + this.editorH, PANEL_COLOR);
        graphics.drawString(this.font,
                Component.translatable("gui.wasmtest.flash.editor_title").getString(),
                this.editorX + 10, this.editorY + 6, TITLE_COLOR, false);
        graphics.drawString(this.font,
                Component.translatable("gui.wasmtest.flash.name_label").getString(),
                this.editorX + 10, this.editorY + 24, DIM_COLOR, false);
        if (!this.editorStatus.isEmpty()) {
            graphics.drawString(this.font,
                    trimToWidth(this.editorStatus, this.editorW - 20),
                    this.editorX + 10, this.editorY + this.editorH - 34,
                    this.editorStatusOk ? OK_COLOR : ERROR_COLOR, false);
        }
    }

    private void drawDialogPanel(GuiGraphics graphics) {
        graphics.fill(0, 0, this.width, this.height, 0x99000000);
        graphics.fill(this.dialogX - 2, this.dialogY - 2, this.dialogX + this.dialogW + 2,
                this.dialogY + this.dialogH + 2, BORDER_COLOR);
        graphics.fill(this.dialogX, this.dialogY, this.dialogX + this.dialogW,
                this.dialogY + this.dialogH, PANEL_COLOR);
        graphics.drawString(this.font, Component.translatable(dialogTitleKey()).getString(),
                this.dialogX + 10, this.dialogY + 10, TITLE_COLOR, false);
        if (this.dialogMode == DialogMode.DELETE) {
            String target = VirtualFileSystem.basename(this.dialogTargetPath);
            String message = Component.translatable("gui.wasmtest.flash.confirm_delete", target).getString();
            graphics.drawString(this.font, trimToWidth(message, this.dialogW - 20),
                    this.dialogX + 10, this.dialogY + 32, TEXT_COLOR, false);
            String hint = Component.translatable("gui.wasmtest.flash.confirm_delete_hint").getString();
            graphics.drawString(this.font, trimToWidth(hint, this.dialogW - 20),
                    this.dialogX + 10, this.dialogY + 46, DIM_COLOR, false);
        } else {
            graphics.drawString(this.font,
                    Component.translatable("gui.wasmtest.flash.name_label").getString(),
                    this.dialogX + 10, this.dialogY + 29, DIM_COLOR, false);
            if (!this.dialogError.isEmpty()) {
                graphics.drawString(this.font, trimToWidth(this.dialogError, this.dialogW - 20),
                        this.dialogX + 10, this.dialogY + 64, ERROR_COLOR, false);
            }
        }
    }

    private String trimToWidth(String text, int maxWidth) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        if (this.font.width(text) <= maxWidth) {
            return text;
        }
        if (maxWidth <= 0) {
            return "";
        }
        String ellipsis = "...";
        int budget = maxWidth - this.font.width(ellipsis);
        if (budget <= 0) {
            return ellipsis;
        }
        int end = text.length();
        while (end > 0 && this.font.width(text.substring(0, end)) > budget) {
            end--;
        }
        return text.substring(0, end) + ellipsis;
    }

    // ------------------------------------------------------------------
    // Input handling
    // ------------------------------------------------------------------

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (this.editorOpen) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                closeEditor();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_S && hasControlDown()) {
                saveEditor();
                return true;
            }
            super.keyPressed(keyCode, scanCode, modifiers);
            return true;
        }
        if (this.dialogMode != null) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                closeDialog();
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                confirmDialog();
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        switch (keyCode) {
            case GLFW.GLFW_KEY_UP -> {
                moveSelection(-1);
                return true;
            }
            case GLFW.GLFW_KEY_DOWN -> {
                moveSelection(1);
                return true;
            }
            case GLFW.GLFW_KEY_PAGE_UP -> {
                this.scrollOffset = Math.max(0, this.scrollOffset - this.visibleRows);
                return true;
            }
            case GLFW.GLFW_KEY_PAGE_DOWN -> {
                int maxScroll = Math.max(0, this.rows.size() - this.visibleRows);
                this.scrollOffset = Math.min(maxScroll, this.scrollOffset + this.visibleRows);
                return true;
            }
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                openSelected();
                return true;
            }
            case GLFW.GLFW_KEY_BACKSPACE -> {
                if (!"/".equals(this.currentPath)) {
                    navigate(VirtualFileSystem.dirname(this.currentPath));
                }
                return true;
            }
            case GLFW.GLFW_KEY_DELETE -> {
                Row row = selectedRow();
                if (row != null && !row.parent()) {
                    openDialog(DialogMode.DELETE, row.path(), "");
                }
                return true;
            }
            case GLFW.GLFW_KEY_F2 -> {
                Row row = selectedRow();
                if (row != null && !row.parent()) {
                    openDialog(DialogMode.RENAME, row.path(), row.name());
                }
                return true;
            }
            default -> {
                return super.keyPressed(keyCode, scanCode, modifiers);
            }
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (this.editorOpen || this.dialogMode != null) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (button == 0 && mouseX >= this.listLeft && mouseX < this.listRight
                && mouseY >= this.listTop && mouseY < this.listBottom) {
            int offset = (int) ((mouseY - this.listTop) / ROW_HEIGHT);
            int index = this.scrollOffset + offset;
            if (index >= 0 && index < this.rows.size()) {
                long now = System.currentTimeMillis();
                if (index == this.selectedIndex && index == this.lastClickRow
                        && now - this.lastClickTime <= DOUBLE_CLICK_MILLIS) {
                    this.lastClickTime = 0L;
                    this.lastClickRow = -1;
                    openSelected();
                } else {
                    this.selectedIndex = index;
                    this.lastClickTime = now;
                    this.lastClickRow = index;
                    updateBaseButtons();
                }
                return true;
            }
            this.selectedIndex = -1;
            updateBaseButtons();
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (this.editorOpen || this.dialogMode != null) {
            return this.getChildAt(mouseX, mouseY)
                    .filter(child -> child.mouseScrolled(mouseX, mouseY, delta))
                    .isPresent();
        }
        if (mouseX < this.left || mouseX > this.right || mouseY < this.top || mouseY > this.bottom) {
            return false;
        }
        int maxScroll = Math.max(0, this.rows.size() - this.visibleRows);
        this.scrollOffset = Mth.clamp(this.scrollOffset - (int) Math.round(delta * 2.0D), 0, maxScroll);
        return true;
    }

    @Override
    public void onClose() {
        this.uploadQueue.clear();
        this.currentUpload = null;
        this.awaitingUpload = null;
        this.timedOutUpload = null;
        if (this.minecraft != null && this.minecraft.player != null) {
            this.minecraft.player.closeContainer();
        }
        super.onClose();
    }

    @Override
    public void removed() {
        this.uploadQueue.clear();
        this.currentUpload = null;
        this.awaitingUpload = null;
        this.timedOutUpload = null;
        super.removed();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
