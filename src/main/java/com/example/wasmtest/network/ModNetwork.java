package com.example.wasmtest.network;

import com.example.wasmtest.WasmComputersMod;
import com.example.wasmtest.client.ClientPacketHandlers;
import com.example.wasmtest.computer.ComputerCaseBlockEntity;
import com.example.wasmtest.computer.EditorLimits;
import com.example.wasmtest.computer.TerminalMenu;
import com.example.wasmtest.computer.VirtualFileSystem;
import com.example.wasmtest.i18n.ModLang;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.loading.FMLEnvironment;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.nio.charset.CharacterCodingException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Forge {@link SimpleChannel} definition with all packets used by the terminal and editor.
 * Incoming terminal and editor packets are checked against the open menu's container id
 * and {@code stillValid} distance, and are rate limited per player. Editor payloads are
 * transferred in bounded UTF-8 chunks with expiring transfer ids.
 */
public final class ModNetwork {
    private static final String PROTOCOL_VERSION = "4";

    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            new ResourceLocation(WasmComputersMod.MODID, "main"),
            () -> PROTOCOL_VERSION,
            PROTOCOL_VERSION::equals,
            PROTOCOL_VERSION::equals);

    private static final TransferTracker SAVE_TRANSFERS = new TransferTracker(64, 4);
    private static final Map<UUID, PlayerLimits> PLAYER_LIMITS = new ConcurrentHashMap<>();

    private static final class PlayerLimits {
        final RateLimiter input = new RateLimiter(20, 10.0D);
        final RateLimiter editor = new RateLimiter(128, 256.0D);
    }

    private static int nextMessageId = 0;

    private ModNetwork() {
    }

    public static void register() {
        CHANNEL.registerMessage(nextMessageId++, TerminalInputPacket.class,
                TerminalInputPacket::encode, TerminalInputPacket::decode, ModNetwork::handleInput,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextMessageId++, TerminalSaveProgramPacket.class,
                TerminalSaveProgramPacket::encode, TerminalSaveProgramPacket::decode, ModNetwork::handleSaveProgram,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        CHANNEL.registerMessage(nextMessageId++, TerminalSyncPacket.class,
                TerminalSyncPacket::encode, TerminalSyncPacket::decode, ModNetwork::handleSync,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(nextMessageId++, EditorResultPacket.class,
                EditorResultPacket::encode, EditorResultPacket::decode, ModNetwork::handleEditorResult,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        CHANNEL.registerMessage(nextMessageId++, OpenEditorPacket.class,
                OpenEditorPacket::encode, OpenEditorPacket::decode, ModNetwork::handleOpenEditor,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
    }

    public static void sendToPlayer(ServerPlayer player, Object message) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), message);
    }

    public static void sendToServer(Object message) {
        CHANNEL.sendToServer(message);
    }

    /** Drops pending editor transfers and rate limits when a player closes the terminal. */
    public static void clearPlayerState(ServerPlayer player) {
        if (player == null) {
            return;
        }
        SAVE_TRANSFERS.clearOwner(player.getUUID());
        PLAYER_LIMITS.remove(player.getUUID());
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

    private static void handleInput(TerminalInputPacket message, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer sender = context.getSender();
        context.enqueueWork(() -> {
            ComputerCaseBlockEntity computer = validateTerminalPacket(sender, message.containerId());
            if (computer == null) {
                return;
            }
            if (!limitsFor(sender).input.tryAcquire()) {
                return;
            }
            computer.handleCommand(message.line(), sender);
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

    private static boolean validateSenderMenuOnly(ServerPlayer sender, int containerId) {
        return sender != null && !sender.hasDisconnected() && !sender.isRemoved()
                && sender.containerMenu instanceof TerminalMenu menu
                && menu.containerId == containerId
                && menu.stillValid(sender);
    }

    private static void handleSync(TerminalSyncPacket message, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> {
            if (FMLEnvironment.dist == Dist.CLIENT) {
                ClientPacketHandlers.handleSync(message);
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
