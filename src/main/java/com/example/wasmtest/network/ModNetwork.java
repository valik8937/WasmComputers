package com.example.wasmtest.network;

import com.example.wasmtest.WasmComputersMod;
import com.example.wasmtest.ModLog;
import com.example.wasmtest.client.ClientPacketHandlers;
import com.example.wasmtest.component.ComponentItem;
import com.example.wasmtest.component.ComponentType;
import com.example.wasmtest.computer.ComputerCaseBlockEntity;
import com.example.wasmtest.computer.ComputerCaseMenu;
import com.example.wasmtest.computer.EditorLimits;
import com.example.wasmtest.computer.FlashDriveMenu;
import com.example.wasmtest.computer.TerminalMenu;
import com.example.wasmtest.computer.VirtualFileSystem;
import com.example.wasmtest.i18n.ModLang;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.NetworkHooks;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.nio.charset.CharacterCodingException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Forge {@link SimpleChannel} definition with all packets used by the terminal, editor and
 * flash-drive file manager. Incoming packets are checked against the open menu's container
 * id and {@code stillValid}, and are rate limited per player. Editor and upload payloads
 * are transferred in bounded chunks with expiring transfer ids.
 */
public final class ModNetwork {
    private static final String PROTOCOL_VERSION = "7";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(WasmComputersMod.MODID, "main"),
            () -> PROTOCOL_VERSION,
            PROTOCOL_VERSION::equals,
            PROTOCOL_VERSION::equals);

    private static final TransferTracker SAVE_TRANSFERS = new TransferTracker(64, 4);
    private static final TransferTracker FLASH_UPLOADS =
            new TransferTracker(16, 2, VirtualFileSystem.FLASH_CAPACITY);
    private static final Map<UUID, PlayerLimits> PLAYER_LIMITS = new ConcurrentHashMap<>();

    private static final class PlayerLimits {
        final RateLimiter rawInput = new RateLimiter(256, 200.0D);
        final RateLimiter resync = new RateLimiter(8, 4.0D);
        final RateLimiter editor = new RateLimiter(128, 256.0D);
        final RateLimiter openFlash = new RateLimiter(16, 4.0D);
        final RateLimiter flashAction = new RateLimiter(40, 20.0D);
        final RateLimiter flashUpload = new RateLimiter(512, 1024.0D);
    }

    private static int nextMessageId = 0;

    private ModNetwork() {
    }

    public static void register() {
        CHANNEL.registerMessage(nextMessageId++, TerminalRawInputPacket.class,
                TerminalRawInputPacket::encode, TerminalRawInputPacket::decode, ModNetwork::handleRawInput,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextMessageId++, TerminalResyncRequestPacket.class,
                TerminalResyncRequestPacket::encode, TerminalResyncRequestPacket::decode, ModNetwork::handleResync,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextMessageId++, TerminalSaveProgramPacket.class,
                TerminalSaveProgramPacket::encode, TerminalSaveProgramPacket::decode, ModNetwork::handleSaveProgram,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextMessageId++, TerminalDeltaPacket.class,
                TerminalDeltaPacket::encode, TerminalDeltaPacket::decode, ModNetwork::handleDelta,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(nextMessageId++, EditorResultPacket.class,
                EditorResultPacket::encode, EditorResultPacket::decode, ModNetwork::handleEditorResult,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(nextMessageId++, OpenEditorPacket.class,
                OpenEditorPacket::encode, OpenEditorPacket::decode, ModNetwork::handleOpenEditor,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(nextMessageId++, FlashDriveActionPacket.class,
                FlashDriveActionPacket::encode, FlashDriveActionPacket::decode, ModNetwork::handleFlashAction,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextMessageId++, FlashDriveUploadPacket.class,
                FlashDriveUploadPacket::encode, FlashDriveUploadPacket::decode, ModNetwork::handleFlashUpload,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextMessageId++, FlashDriveSyncPacket.class,
                FlashDriveSyncPacket::encode, FlashDriveSyncPacket::decode, ModNetwork::handleFlashSync,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(nextMessageId++, OpenFlashDrivePacket.class,
                OpenFlashDrivePacket::encode, OpenFlashDrivePacket::decode, ModNetwork::handleOpenFlashDrive,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
    }

    public static void sendToPlayer(ServerPlayer player, Object message) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), message);
    }

    public static void sendToServer(Object message) {
        CHANNEL.sendToServer(message);
    }

    /** Drops pending editor transfers and rate limits when a player closes a menu. */
    public static void clearPlayerState(ServerPlayer player) {
        if (player == null) {
            return;
        }
        SAVE_TRANSFERS.clearOwner(player.getUUID());
        FLASH_UPLOADS.clearOwner(player.getUUID());
        PLAYER_LIMITS.remove(player.getUUID());
    }

    /** Drops pending flash-drive uploads and rate limits when the file manager closes. */
    public static void clearFlashPlayerState(ServerPlayer player) {
        clearPlayerState(player);
    }

    private static PlayerLimits limitsFor(ServerPlayer player) {
        return PLAYER_LIMITS.computeIfAbsent(player.getUUID(), id -> new PlayerLimits());
    }

    /**
     * Validates that the sender still has this exact terminal menu open, is within reach
     * of the computer case, and that the case block entity still exists.
     */
    private static ComputerCaseBlockEntity validateTerminalPacket(ServerPlayer sender, int containerId) {
        if (sender == null || sender.hasDisconnected() || sender.isRemoved()) {
            return null;
        }
        if (!(sender.containerMenu instanceof TerminalMenu menu)
                || menu.containerId != containerId
                || !menu.stillValid(sender)) {
            return null;
        }
        if (!(sender.level().getBlockEntity(menu.getCasePos()) instanceof ComputerCaseBlockEntity computer)
                || !computer.stillValid(sender)) {
            return null;
        }
        return computer;
    }

    private static FlashDriveMenu validateFlashMenu(ServerPlayer sender, int containerId) {
        if (sender == null || sender.hasDisconnected() || sender.isRemoved()) {
            return null;
        }
        if (!(sender.containerMenu instanceof FlashDriveMenu menu)
                || menu.containerId != containerId
                || !menu.stillValid(sender)
                || !menu.isReady()) {
            return null;
        }
        return menu;
    }

    private static void handleRawInput(TerminalRawInputPacket message, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer sender = context.getSender();
        context.enqueueWork(() -> {
            ComputerCaseBlockEntity computer = validateTerminalPacket(sender, message.containerId());
            if (computer == null) {
                return;
            }
            if (!limitsFor(sender).rawInput.tryAcquire()) {
                return;
            }
            computer.handleRawInput(message, sender);
        });
        context.setPacketHandled(true);
    }

    private static void handleResync(TerminalResyncRequestPacket message, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer sender = context.getSender();
        context.enqueueWork(() -> {
            ComputerCaseBlockEntity computer = validateTerminalPacket(sender, message.containerId());
            if (computer == null) {
                return;
            }
            if (!limitsFor(sender).resync.tryAcquire()) {
                return;
            }
            computer.sendFullScreen(sender);
        });
        context.setPacketHandled(true);
    }

    private static void handleSaveProgram(TerminalSaveProgramPacket message, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer sender = context.getSender();
        context.enqueueWork(() -> {
            if (sender == null) {
                return;
            }
            ComputerCaseBlockEntity computer = validateTerminalPacket(sender, message.containerId());
            if (computer == null) {
                if (validateSenderMenuOnly(sender, message.containerId())) {
                    sendToPlayer(sender, new EditorResultPacket(message.containerId(), false,
                            ModLang.tr("network.wasmtest.computer_not_found")));
                }
                return;
            }
            if (!limitsFor(sender).editor.tryAcquire()) {
                return;
            }
            TransferTracker.Result result;
            try {
                result = SAVE_TRANSFERS.accept(sender.getUUID(), message.containerId(), message.transferId(),
                        message.name(), message.chunkIndex(), message.chunkCount(), message.totalBytes(),
                        message.chunk(), System.currentTimeMillis());
            } catch (IllegalArgumentException | IllegalStateException e) {
                ModLog.warn("Rejected editor transfer from "
                        + sender.getName().getString() + ": " + e.getMessage());
                sendToPlayer(sender, new EditorResultPacket(message.containerId(), false,
                        ModLang.tr("network.wasmtest.transfer_invalid")));
                return;
            }
            if (!result.complete()) {
                return;
            }
            String code;
            try {
                code = result.assembler().assembleUtf8();
            } catch (CharacterCodingException e) {
                ModLog.warn("Editor transfer from "
                        + sender.getName().getString() + " is not valid UTF-8");
                sendToPlayer(sender, new EditorResultPacket(message.containerId(), false,
                        ModLang.tr("network.wasmtest.invalid_encoding")));
                return;
            }
            String normalized = VirtualFileSystem.editorFileName(result.label());
            String error = computer.saveProgram(normalized, code);
            if (error != null) {
                sendToPlayer(sender, new EditorResultPacket(message.containerId(), false, error));
            } else {
                int bytes = EditorLimits.utf8Length(code);
                sendToPlayer(sender, new EditorResultPacket(message.containerId(), true,
                        ModLang.tr("network.wasmtest.program_saved", normalized, bytes)));
            }
        });
        context.setPacketHandled(true);
    }

    private static void handleFlashAction(FlashDriveActionPacket message, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer sender = context.getSender();
        context.enqueueWork(() -> {
            FlashDriveMenu menu = validateFlashMenu(sender, message.containerId());
            if (menu == null) {
                return;
            }
            if (!limitsFor(sender).flashAction.tryAcquire()) {
                return;
            }
            menu.handleAction(sender, message);
        });
        context.setPacketHandled(true);
    }

    private static void handleOpenFlashDrive(OpenFlashDrivePacket message, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer sender = context.getSender();
        context.enqueueWork(() -> {
            if (sender == null || sender.hasDisconnected() || sender.isRemoved()) {
                return;
            }
            if (!(sender.containerMenu instanceof ComputerCaseMenu menu)
                    || menu.containerId != message.containerId()
                    || !menu.stillValid(sender)) {
                return;
            }
            if (!limitsFor(sender).openFlash.tryAcquire()) {
                return;
            }
            if (!(sender.level().getBlockEntity(menu.getCasePos()) instanceof ComputerCaseBlockEntity computer)
                    || !computer.stillValid(sender)) {
                return;
            }
            int slot = message.slot();
            if (slot < 0 || slot >= ComputerCaseBlockEntity.SLOT_COUNT) {
                return;
            }
            ItemStack stack = computer.getItem(slot);
            if (stack.isEmpty() || !(stack.getItem() instanceof ComponentItem componentItem)) {
                return;
            }
            ComponentType type = componentItem.getComponentType();
            if (type != ComponentType.FLASH_DRIVE && type != ComponentType.BIOS_FLASH_DRIVE) {
                return;
            }
            if (computer.getMountedDrive(slot) == null) {
                return;
            }
            SimpleMenuProvider provider = new SimpleMenuProvider(
                    (containerId, inventory, p) -> new FlashDriveMenu(containerId, inventory,
                            menu.getCasePos(), slot),
                    Component.translatable("gui.wasmtest.flash.title"));
            NetworkHooks.openScreen(sender, provider, buffer -> {
                buffer.writeBlockPos(menu.getCasePos());
                buffer.writeVarInt(slot);
            });
        });
        context.setPacketHandled(true);
    }

    private static void handleFlashUpload(FlashDriveUploadPacket message, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer sender = context.getSender();
        context.enqueueWork(() -> {
            FlashDriveMenu menu = validateFlashMenu(sender, message.containerId());
            if (menu == null) {
                return;
            }
            if (!limitsFor(sender).flashUpload.tryAcquire()) {
                return;
            }
            String path = message.path() == null ? "" : message.path();
            String label = (message.overwrite() ? "1|" : "0|") + path;
            TransferTracker.Result result;
            try {
                result = FLASH_UPLOADS.accept(sender.getUUID(), message.containerId(), message.transferId(),
                        label, message.chunkIndex(), message.chunkCount(), message.totalBytes(), message.chunk(),
                        System.currentTimeMillis());
            } catch (IllegalArgumentException | IllegalStateException e) {
                ModLog.warn("Rejected flash upload from "
                        + sender.getName().getString() + ": " + e.getMessage());
                menu.sendError(sender, message.transferId(), ModLang.tr("network.wasmtest.transfer_invalid"));
                return;
            }
            if (!result.complete()) {
                return;
            }
            menu.handleUpload(sender, message.transferId(), path, message.overwrite(),
                    result.assembler().assemble());
        });
        context.setPacketHandled(true);
    }

    private static boolean validateSenderMenuOnly(ServerPlayer sender, int containerId) {
        return sender != null && !sender.hasDisconnected() && !sender.isRemoved()
                && sender.containerMenu instanceof TerminalMenu menu
                && menu.containerId == containerId
                && menu.stillValid(sender);
    }

    private static void handleDelta(TerminalDeltaPacket message, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                ClientPacketHandlers.handleDelta(message);
            }
        });
        context.setPacketHandled(true);
    }

    private static void handleFlashSync(FlashDriveSyncPacket message, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                ClientPacketHandlers.handleFlashSync(message);
            }
        });
        context.setPacketHandled(true);
    }

    private static void handleEditorResult(EditorResultPacket message, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                ClientPacketHandlers.handleEditorResult(message);
            }
        });
        context.setPacketHandled(true);
    }

    private static void handleOpenEditor(OpenEditorPacket message, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                ClientPacketHandlers.handleOpenEditor(message);
            }
        });
        context.setPacketHandled(true);
    }
}
