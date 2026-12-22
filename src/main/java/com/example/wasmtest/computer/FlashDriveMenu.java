package com.example.wasmtest.computer;

import com.example.wasmtest.WasmComputersMod;
import com.example.wasmtest.ModLog;
import com.example.wasmtest.component.ComponentItem;
import com.example.wasmtest.component.ComponentType;
import com.example.wasmtest.i18n.ModLang;
import com.example.wasmtest.network.FlashDriveActionPacket;
import com.example.wasmtest.network.FlashDriveSyncPacket;
import com.example.wasmtest.network.ModNetwork;
import com.example.wasmtest.network.OpenEditorPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.charset.CharacterCodingException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Server-side file manager for a regular USB flash drive opened by right-clicking it in
 * hand. The menu owns no inventory slots: listings and results are synchronized through
 * {@link FlashDriveSyncPacket}, and every mutation is written back to the drive's
 * {@code <world>/wasm_data/<uuid>/filesystem.wfs} image immediately.
 */
public class FlashDriveMenu extends AbstractContainerMenu {
    private static final int CLAIM_SLOT = 0;

    private final InteractionHand hand;
    private final boolean serverSide;
    private ServerPlayer owner;
    private ItemStack stack = ItemStack.EMPTY;
    private Path dataRoot;
    private VirtualFileSystem filesystem;
    private UUID driveId;
    private String currentPath = "/";
    private boolean valid;
    private ComputerCaseBlockEntity computer;
    private BlockPos computerPos;
    private int computerSlot = -1;

    public FlashDriveMenu(int containerId, Inventory playerInventory, boolean offhand) {
        super(WasmComputersMod.FLASH_DRIVE_MENU.get(), containerId);
        this.hand = offhand ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        Player player = playerInventory.player;
        if (player instanceof ServerPlayer serverPlayer) {
            this.serverSide = true;
            this.owner = serverPlayer;
            this.stack = serverPlayer.getItemInHand(this.hand);
            ComponentType driveType = flashType(this.stack);
            if (driveType == null || serverPlayer.getServer() == null) {
                this.valid = false;
                return;
            }
            this.dataRoot = serverPlayer.getServer().getWorldPath(LevelResource.ROOT)
                    .resolve(DriveStorage.DATA_DIRECTORY);
            try {
                this.filesystem = DriveStorage.loadForOwner(this.stack, driveType,
                        this.dataRoot, this, CLAIM_SLOT);
                this.driveId = DriveStorage.storedUuid(this.stack.getTag());
                this.valid = this.driveId != null;
            } catch (RuntimeException e) {
                ModLog.error("Failed to open flash drive file manager for "
                        + serverPlayer.getName().getString(), e);
                this.valid = false;
            }
        } else {
            this.serverSide = false;
            this.valid = true;
        }
    }

    /**
     * Opens the file manager for a flash drive installed in a computer case slot. The menu
     * edits the same in-memory filesystem the computer has mounted, so changes are visible
     * in WASM-OS immediately and are written back through the computer's drive storage.
     */
    public FlashDriveMenu(int containerId, Inventory playerInventory, BlockPos computerPos, int slot) {
        super(WasmComputersMod.FLASH_DRIVE_SLOT_MENU.get(), containerId);
        this.hand = InteractionHand.MAIN_HAND;
        this.computerPos = computerPos;
        this.computerSlot = slot;
        Player player = playerInventory.player;
        if (player instanceof ServerPlayer serverPlayer) {
            this.serverSide = true;
            this.owner = serverPlayer;
            if (serverPlayer.level().getBlockEntity(computerPos) instanceof ComputerCaseBlockEntity caseComputer) {
                this.computer = caseComputer;
                this.stack = caseComputer.getItem(slot);
                ComponentType type = flashType(this.stack);
                MountedDrive drive = caseComputer.getMountedDrive(slot);
                if (type != null && drive != null && drive.type() == type) {
                    this.filesystem = drive.filesystem();
                    this.driveId = DriveStorage.storedUuid(this.stack.getTag());
                    this.valid = this.driveId != null;
                } else {
                    this.valid = false;
                }
            } else {
                this.valid = false;
            }
        } else {
            this.serverSide = false;
            this.valid = true;
        }
    }

    private static ComponentType flashType(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof ComponentItem componentItem)) {
            return null;
        }
        ComponentType type = componentItem.getComponentType();
        return type == ComponentType.FLASH_DRIVE || type == ComponentType.BIOS_FLASH_DRIVE ? type : null;
    }

    private static boolean isFlashDrive(ItemStack stack) {
        return flashType(stack) != null;
    }

    public boolean isReady() {
        return serverSide && valid && filesystem != null;
    }

    @Override
    public boolean stillValid(Player player) {
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return true;
        }
        if (!isReady() || serverPlayer != owner) {
            return false;
        }
        if (computer != null) {
            if (computerPos == null || serverPlayer.level().getBlockEntity(computerPos) != computer
                    || !computer.stillValid(serverPlayer)) {
                return false;
            }
            ItemStack installed = computer.getItem(computerSlot);
            if (!isFlashDrive(installed)) {
                return false;
            }
            UUID id = DriveStorage.storedUuid(installed.getTag());
            return driveId != null && driveId.equals(id);
        }
        ItemStack held = serverPlayer.getItemInHand(hand);
        if (!isFlashDrive(held)) {
            return false;
        }
        UUID id = DriveStorage.storedUuid(held.getTag());
        return driveId != null && driveId.equals(id);
    }

    private boolean saveFilesystem() {
        if (!serverSide || filesystem == null || !filesystem.isDirty()) {
            return true;
        }
        if (computer != null) {
            boolean saved = computer.saveMountedDrive(computerSlot);
            if (!saved) {
                ModLog.error("Failed to save flash drive in computer slot " + computerSlot
                        + " at " + computerPos);
            }
            if (saved && owner != null) {
                owner.getInventory().setChanged();
            }
            return saved;
        }
        if (stack.isEmpty() || dataRoot == null) {
            return false;
        }
        try {
            boolean saved = DriveStorage.save(stack, filesystem, dataRoot);
            if (!saved) {
                ModLog.error("Failed to save flash drive image for "
                        + (owner == null ? "unknown player" : owner.getName().getString()));
            }
            if (saved && owner != null) {
                owner.getInventory().setChanged();
            }
            return saved;
        } catch (RuntimeException e) {
            ModLog.error("Failed to save flash drive image", e);
            return false;
        }
    }

    /** Maps common VirtualFileSystem error strings to localized messages. */
    private static String localizedError(String error) {
        if (error == null || error.isEmpty()) {
            return ModLang.tr("network.wasmtest.flash.unknown_error");
        }
        if (error.startsWith("Invalid file name")) {
            return ModLang.tr("network.wasmtest.flash.invalid_name");
        }
        if (error.startsWith("Path too long")) {
            return ModLang.tr("network.wasmtest.flash.path_too_long");
        }
        if (error.startsWith("Path too deep")) {
            return ModLang.tr("network.wasmtest.flash.path_too_deep");
        }
        if (error.startsWith("File too large")) {
            return ModLang.tr("network.wasmtest.flash.file_too_large",
                    ModLang.formatBytes(VirtualFileSystem.MAX_FILE_SIZE));
        }
        if (error.startsWith("Disk full")) {
            return ModLang.tr("network.wasmtest.flash.disk_full");
        }
        if (error.startsWith("Directory full")) {
            return ModLang.tr("network.wasmtest.flash.directory_full");
        }
        if (error.startsWith("Filesystem full")) {
            return ModLang.tr("network.wasmtest.flash.filesystem_full");
        }
        return switch (error) {
            case "File exists" -> ModLang.tr("network.wasmtest.flash.file_exists");
            case "No such file or directory" -> ModLang.tr("network.wasmtest.flash.no_such_file");
            case "Is a directory" -> ModLang.tr("network.wasmtest.flash.is_directory");
            case "Not a directory" -> ModLang.tr("network.wasmtest.flash.not_directory");
            case "Directory not empty" -> ModLang.tr("network.wasmtest.flash.directory_not_empty");
            case "Cannot remove root directory", "Cannot rename root directory" ->
                    ModLang.tr("network.wasmtest.flash.cannot_modify_root");
            default -> error;
        };
    }

    private void sendSync(ServerPlayer player, boolean ok, String message) {
        sendSync(player, ok, message, "", false, null);
    }

    private void sendSync(ServerPlayer player, boolean ok, String message, String savedPath) {
        sendSync(player, ok, message, savedPath, false, null);
    }

    private void sendSync(ServerPlayer player, boolean ok, String message, String savedPath, boolean uploadResult,
                          UUID transferId) {
        if (filesystem == null) {
            return;
        }
        List<VirtualFileSystem.Entry> listing = filesystem.list(currentPath);
        if (listing == null) {
            currentPath = "/";
            listing = filesystem.list("/");
        }
        List<FlashDriveSyncPacket.Entry> entries = new ArrayList<>(listing == null ? 0 : listing.size());
        if (listing != null) {
            for (VirtualFileSystem.Entry entry : listing) {
                entries.add(new FlashDriveSyncPacket.Entry(entry.name(), entry.directory(), entry.size()));
            }
        }
        ModNetwork.sendToPlayer(player, new FlashDriveSyncPacket(
                this.containerId,
                currentPath,
                entries,
                filesystem.usedBytes(),
                filesystem.capacityBytes(),
                ok,
                message == null ? "" : message,
                savedPath == null ? "" : savedPath,
                uploadResult,
                transferId));
    }

    /** Sends an error listing when an upload packet fails validation. */
    public void sendError(ServerPlayer player, UUID transferId, String message) {
        if (isReady() && player == owner) {
            sendSync(player, false, message, "", true, transferId);
        }
    }

    public void handleAction(ServerPlayer player, FlashDriveActionPacket message) {
        if (!isReady() || player != owner) {
            return;
        }
        String path = VirtualFileSystem.normalizePath(message.path());
        switch (message.action()) {
            case FlashDriveActionPacket.ACTION_LIST -> {
                if (filesystem.isDirectory(path)) {
                    currentPath = path;
                    sendSync(player, true, "");
                } else {
                    sendSync(player, false, ModLang.tr("network.wasmtest.flash.no_such_directory"));
                }
            }
            case FlashDriveActionPacket.ACTION_CREATE_DIR -> createDirectory(player, path, message.name());
            case FlashDriveActionPacket.ACTION_DELETE -> deleteEntry(player, path, message.flag());
            case FlashDriveActionPacket.ACTION_RENAME -> renameEntry(player, path, message.name());
            case FlashDriveActionPacket.ACTION_READ_FILE -> readFile(player, path);
            default -> sendSync(player, false, ModLang.tr("network.wasmtest.flash.unknown_action"));
        }
    }

    private void createDirectory(ServerPlayer player, String parentPath, String rawName) {
        String parent = parentPath;
        if (!filesystem.isDirectory(parent)) {
            sendSync(player, false, ModLang.tr("network.wasmtest.flash.no_such_directory"));
            return;
        }
        String name = rawName == null ? "" : rawName.trim();
        if (!VirtualFileSystem.isValidName(name)) {
            sendSync(player, false, ModLang.tr("network.wasmtest.flash.invalid_name"));
            return;
        }
        String error = filesystem.mkdir(VirtualFileSystem.childPath(parent, name), false);
        if (error != null) {
            sendSync(player, false, localizedError(error));
            return;
        }
        if (!saveFilesystem()) {
            sendSync(player, false, ModLang.tr("network.wasmtest.flash.save_failed"));
            return;
        }
        currentPath = parent;
        sendSync(player, true, ModLang.tr("network.wasmtest.flash.folder_created", name));
    }

    private void deleteEntry(ServerPlayer player, String path, boolean recursive) {
        if (path.equals("/")) {
            sendSync(player, false, ModLang.tr("network.wasmtest.flash.cannot_delete_root"));
            return;
        }
        String name = VirtualFileSystem.basename(path);
        String error = filesystem.delete(path, recursive);
        if (error != null) {
            sendSync(player, false, localizedError(error));
            return;
        }
        if (!saveFilesystem()) {
            sendSync(player, false, ModLang.tr("network.wasmtest.flash.save_failed"));
            return;
        }
        sendSync(player, true, ModLang.tr("network.wasmtest.flash.deleted", name));
    }

    private void renameEntry(ServerPlayer player, String path, String rawNewName) {
        String newName = rawNewName == null ? "" : rawNewName.trim();
        if (!VirtualFileSystem.isValidName(newName)) {
            sendSync(player, false, ModLang.tr("network.wasmtest.flash.invalid_name"));
            return;
        }
        String oldName = VirtualFileSystem.basename(path);
        String error = filesystem.rename(path, newName);
        if (error != null) {
            sendSync(player, false, localizedError(error));
            return;
        }
        if (!saveFilesystem()) {
            sendSync(player, false, ModLang.tr("network.wasmtest.flash.save_failed"));
            return;
        }
        sendSync(player, true, ModLang.tr("network.wasmtest.flash.renamed", oldName, newName));
    }

    private void readFile(ServerPlayer player, String path) {
        byte[] data = filesystem.readFile(path);
        if (data == null) {
            sendSync(player, false, ModLang.tr(filesystem.isDirectory(path)
                    ? "network.wasmtest.flash.is_directory"
                    : "network.wasmtest.flash.no_such_file"));
            return;
        }
        boolean readOnly;
        String content;
        if (EditorLimits.isBinary(data)) {
            readOnly = true;
            content = EditorLimits.binaryInfo(data);
        } else if (data.length > EditorLimits.MAX_BYTES) {
            sendSync(player, false, ModLang.tr("network.wasmtest.flash.file_too_large",
                    ModLang.formatBytes(EditorLimits.MAX_BYTES)));
            return;
        } else {
            try {
                content = EditorLimits.decodeStrictUtf8(data);
                readOnly = false;
            } catch (CharacterCodingException e) {
                readOnly = true;
                content = EditorLimits.binaryInfo(data);
            }
        }
        UUID transferId = UUID.randomUUID();
        for (OpenEditorPacket packet : OpenEditorPacket.split(containerId, transferId, path, content, readOnly)) {
            ModNetwork.sendToPlayer(player, packet);
        }
    }

    /** Called when a chunked upload finishes assembling; writes the file and syncs the UI. */
    public void handleUpload(ServerPlayer player, UUID transferId, String rawPath, boolean overwrite, byte[] bytes) {
        if (!isReady() || player != owner) {
            return;
        }
        String target = VirtualFileSystem.normalizePath(rawPath);
        if (target.equals("/")) {
            sendSync(player, false, ModLang.tr("network.wasmtest.flash.invalid_name"), "", true, transferId);
            return;
        }
        String parent = VirtualFileSystem.dirname(target);
        String name = VirtualFileSystem.basename(target);
        if (!VirtualFileSystem.isValidName(name) || !filesystem.isDirectory(parent)) {
            sendSync(player, false, ModLang.tr("network.wasmtest.flash.no_such_directory"), "", true, transferId);
            return;
        }
        if (!overwrite && filesystem.exists(target)) {
            String unique = uniqueChildPath(parent, name);
            if (unique == null) {
                sendSync(player, false, ModLang.tr("network.wasmtest.flash.directory_full"), "", true, transferId);
                return;
            }
            target = unique;
        }
        byte[] payload = bytes == null ? new byte[0] : bytes;
        String error = filesystem.writeFile(target, payload);
        if (error != null) {
            sendSync(player, false, localizedError(error), "", true, transferId);
            return;
        }
        if (!saveFilesystem()) {
            sendSync(player, false, ModLang.tr("network.wasmtest.flash.save_failed"), "", true, transferId);
            return;
        }
        String actualName = VirtualFileSystem.basename(target);
        String key = overwrite ? "network.wasmtest.flash.saved" : "network.wasmtest.flash.uploaded";
        sendSync(player, true, ModLang.tr(key, actualName, payload.length), target, true, transferId);
    }

    private String uniqueChildPath(String parent, String name) {
        int dot = name.lastIndexOf('.');
        String base;
        String extension;
        if (dot > 0 && name.length() - dot <= 8) {
            base = name.substring(0, dot);
            extension = name.substring(dot);
        } else {
            base = name;
            extension = "";
        }
        for (int index = 1; index < 1000; index++) {
            String suffix = "_" + index;
            int maxBase = Math.max(1, VirtualFileSystem.MAX_NAME_LENGTH - suffix.length() - extension.length());
            String candidateBase = base.length() > maxBase ? base.substring(0, maxBase) : base;
            String candidate = candidateBase + suffix + extension;
            String path = VirtualFileSystem.childPath(parent, candidate);
            if (!filesystem.exists(path)) {
                return path;
            }
        }
        return null;
    }

    @Override
    public void removed(Player player) {
        if (serverSide && owner != null) {
            saveFilesystem();
            if (computer == null) {
                DriveStorage.releaseOwner(this);
            }
            ModNetwork.clearFlashPlayerState(owner);
        }
        super.removed(player);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return ItemStack.EMPTY;
    }
}
