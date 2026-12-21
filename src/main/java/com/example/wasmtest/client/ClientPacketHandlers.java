package com.example.wasmtest.client;

import com.example.wasmtest.computer.EditorLimits;
import com.example.wasmtest.network.ChunkedTransfer;
import com.example.wasmtest.network.EditorResultPacket;
import com.example.wasmtest.network.FlashDriveSyncPacket;
import com.example.wasmtest.network.OpenEditorPacket;
import com.example.wasmtest.network.TerminalSyncPacket;
import com.example.wasmtest.network.TransferTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.nio.charset.CharacterCodingException;
import java.util.UUID;

/** Client-only packet handlers (always invoked through DistExecutor on the client thread). */
@OnlyIn(Dist.CLIENT)
public final class ClientPacketHandlers {
    private static final UUID CLIENT_OWNER = new UUID(0L, 0L);
    private static final TransferTracker OPEN_TRANSFERS = new TransferTracker(16, 4);

    private ClientPacketHandlers() {
    }

    public static void handleSync(TerminalSyncPacket message) {
        ClientTerminalState.update(message.pos(), message.powered(), message.busy(),
                message.usedBytes(), message.capacityBytes(), message.cwd(), message.lines());
    }

    public static void handleFlashSync(FlashDriveSyncPacket message) {
        if (Minecraft.getInstance().screen instanceof FlashDriveScreen screen
                && screen.getMenu().containerId == message.containerId()) {
            screen.onSync(message);
        }
    }

    public static void handleEditorResult(EditorResultPacket message) {
        if (Minecraft.getInstance().screen instanceof TerminalScreen screen
                && screen.getMenu().containerId == message.containerId()) {
            screen.onEditorResult(message.ok(), message.message());
        }
    }

    public static void handleOpenEditor(OpenEditorPacket message) {
        Screen screen = Minecraft.getInstance().screen;
        int containerId;
        if (screen instanceof TerminalScreen terminal) {
            containerId = terminal.getMenu().containerId;
        } else if (screen instanceof FlashDriveScreen flash) {
            containerId = flash.getMenu().containerId;
        } else {
            return;
        }
        if (containerId != message.containerId()) {
            return;
        }
        String content;
        try {
            TransferTracker.Result result = OPEN_TRANSFERS.accept(CLIENT_OWNER, message.containerId(),
                    message.transferId(), message.path(), message.chunkIndex(), message.chunkCount(),
                    message.totalBytes(), message.chunk(), System.currentTimeMillis());
            if (!result.complete()) {
                return;
            }
            content = result.assembler().assembleUtf8();
        } catch (CharacterCodingException | IllegalArgumentException | IllegalStateException ignored) {
            // Malformed or expired transfer chunks are dropped.
            return;
        }
        if (EditorLimits.utf8Length(content) > EditorLimits.MAX_BYTES) {
            return;
        }
        if (screen instanceof TerminalScreen terminal) {
            terminal.onOpenEditor(message.path(), content, message.readOnly());
        } else if (screen instanceof FlashDriveScreen flash) {
            flash.onOpenEditor(message.path(), content, message.readOnly());
        }
    }
}
