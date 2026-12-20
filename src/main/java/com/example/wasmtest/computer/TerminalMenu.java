package com.example.wasmtest.computer;

import com.example.wasmtest.WasmComputersMod;
import com.example.wasmtest.network.ModNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;

/** Server-driven terminal window; has no item slots, only a link to the computer case. */
public class TerminalMenu extends AbstractContainerMenu {
    private final BlockPos casePos;

    public TerminalMenu(int containerId, Inventory playerInventory, BlockPos casePos) {
        super(WasmComputersMod.TERMINAL_MENU.get(), containerId);
        this.casePos = casePos;
    }

    public BlockPos getCasePos() {
        return casePos;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        return ItemStack.EMPTY;
    }

    @Override
    public boolean stillValid(Player player) {
        return player.level().getBlockState(casePos).getBlock() instanceof ComputerCaseBlock
                && player.distanceToSqr(casePos.getX() + 0.5D, casePos.getY() + 0.5D, casePos.getZ() + 0.5D) <= 64.0D;
    }

    @Override
    public void removed(Player player) {
        if (player instanceof ServerPlayer serverPlayer
                && serverPlayer.level().getBlockEntity(casePos) instanceof ComputerCaseBlockEntity computer) {
            computer.removeViewer(serverPlayer);
        }
        if (player instanceof ServerPlayer serverPlayer) {
            ModNetwork.clearPlayerState(serverPlayer);
        }
        super.removed(player);
    }
}
