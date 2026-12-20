package com.example.wasmtest.computer;

import com.example.wasmtest.WasmComputersMod;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * OpenComputers-style case GUI: 8 hardware slots on the motherboard, player inventory below
 * and a single power button handled through {@link #clickMenuButton(Player, int)}.
 */
public class ComputerCaseMenu extends AbstractContainerMenu {
    public static final int MACHINE_SLOTS = ComputerCaseBlockEntity.SLOT_COUNT;
    public static final int BUTTON_POWER = 0;

    public static final int DATA_POWERED = 0;
    public static final int DATA_BUSY = 1;
    public static final int DATA_CPU = 2;
    public static final int DATA_RAM = 3;
    public static final int DATA_GPU = 4;
    public static final int DATA_SSD = 5;
    public static final int DATA_HDD = 6;
    public static final int DATA_FLASH = 7;
    public static final int DATA_EXPANSION = 8;
    public static final int DATA_COUNT = 9;

    // Top-left corners of the 18x18 slot frames inside computer_case_gui.png, plus the
    // vanilla 1px item offset.
    private static final int[] MACHINE_SLOT_X = {57, 89, 89, 57, 131, 131, 153, 153, 153};
    private static final int[] MACHINE_SLOT_Y = {27, 14, 38, 53, 14, 36, 14, 36, 58};

    private final BlockPos pos;
    private final Container machine;
    private final ContainerData data;

    public ComputerCaseMenu(int containerId, Inventory playerInventory, BlockPos pos) {
        super(WasmComputersMod.COMPUTER_CASE_MENU.get(), containerId);
        this.pos = pos;

        BlockEntity blockEntity = playerInventory.player != null && playerInventory.player.level() != null
                ? playerInventory.player.level().getBlockEntity(pos)
                : null;
        if (blockEntity instanceof ComputerCaseBlockEntity computer && playerInventory.player instanceof ServerPlayer) {
            this.machine = computer;
            this.data = serverData(computer);
        } else {
            this.machine = new SimpleContainer(MACHINE_SLOTS);
            this.data = new SimpleContainerData(DATA_COUNT);
        }
        this.addDataSlots(this.data);

        for (int i = 0; i < MACHINE_SLOTS; i++) {
            this.addSlot(new MachineSlot(this.machine, i, MACHINE_SLOT_X[i], MACHINE_SLOT_Y[i]));
        }

        // Player inventory: background slots start at y=84 with an 18px pitch; hotbar at y=142.
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                this.addSlot(new Slot(playerInventory, col + row * 9 + 9, 9 + col * 18, 85 + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) {
            this.addSlot(new Slot(playerInventory, col, 9 + col * 18, 143));
        }
    }

    private static ContainerData serverData(ComputerCaseBlockEntity computer) {
        return new ContainerData() {
            @Override
            public int get(int index) {
                HardwareInfo hardware = computer.hardware();
                return switch (index) {
                    case DATA_POWERED -> computer.isPowered() ? 1 : 0;
                    case DATA_BUSY -> computer.isBusy() ? 1 : 0;
                    case DATA_CPU -> hardware.cpu() > 0 ? 1 : 0;
                    case DATA_RAM -> hardware.ram();
                    case DATA_GPU -> hardware.gpu() > 0 ? 1 : 0;
                    case DATA_SSD -> hardware.ssd();
                    case DATA_HDD -> hardware.hdd();
                    case DATA_FLASH -> hardware.flash() + hardware.biosFlash() > 0 ? 1 : 0;
                    case DATA_EXPANSION -> computer.getItem(ComputerCaseBlockEntity.SLOT_EXPANSION).isEmpty() ? 0 : 1;
                    default -> 0;
                };
            }

            @Override
            public void set(int index, int value) {
            }

            @Override
            public int getCount() {
                return DATA_COUNT;
            }
        };
    }

    public BlockPos getCasePos() {
        return pos;
    }

    public boolean isPowered() {
        return this.data.get(DATA_POWERED) != 0;
    }

    public boolean isBusy() {
        return this.data.get(DATA_BUSY) != 0;
    }

    public boolean hasCpu() {
        return this.data.get(DATA_CPU) != 0;
    }

    public int ramCount() {
        return this.data.get(DATA_RAM);
    }

    public boolean hasGpu() {
        return this.data.get(DATA_GPU) != 0;
    }

    public int ssdCount() {
        return this.data.get(DATA_SSD);
    }

    public int hddCount() {
        return this.data.get(DATA_HDD);
    }

    public boolean hasFlash() {
        return this.data.get(DATA_FLASH) != 0;
    }

    @Override
    public boolean clickMenuButton(Player player, int id) {
        if (id == BUTTON_POWER && player instanceof ServerPlayer serverPlayer) {
            if (player.level().getBlockEntity(pos) instanceof ComputerCaseBlockEntity computer) {
                computer.togglePower(serverPlayer);
                return true;
            }
        }
        return false;
    }

    @Override
    public ItemStack quickMoveStack(Player player, int index) {
        ItemStack result = ItemStack.EMPTY;
        Slot slot = this.slots.get(index);
        if (slot != null && slot.hasItem()) {
            ItemStack stack = slot.getItem();
            result = stack.copy();
            if (index < MACHINE_SLOTS) {
                if (!this.moveItemStackTo(stack, MACHINE_SLOTS, this.slots.size(), true)) {
                    return ItemStack.EMPTY;
                }
            } else if (!this.moveItemStackTo(stack, 0, MACHINE_SLOTS, false)) {
                if (index < MACHINE_SLOTS + 27) {
                    if (!this.moveItemStackTo(stack, MACHINE_SLOTS + 27, this.slots.size(), false)) {
                        return ItemStack.EMPTY;
                    }
                } else if (!this.moveItemStackTo(stack, MACHINE_SLOTS, MACHINE_SLOTS + 27, false)) {
                    return ItemStack.EMPTY;
                }
            }
            if (stack.isEmpty()) {
                slot.setByPlayer(ItemStack.EMPTY);
            } else {
                slot.setChanged();
            }
            if (stack.getCount() == result.getCount()) {
                return ItemStack.EMPTY;
            }
            slot.onTake(player, stack);
        }
        return result;
    }

    @Override
    public boolean stillValid(Player player) {
        return player.level().getBlockState(pos).getBlock() instanceof ComputerCaseBlock
                && player.distanceToSqr(pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D) <= 64.0D;
    }

    private static final class MachineSlot extends Slot {
        private final int machineIndex;

        private MachineSlot(Container container, int slot, int x, int y) {
            super(container, slot, x, y);
            this.machineIndex = slot;
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return ComputerCaseBlockEntity.isValidForSlot(machineIndex, stack);
        }

        @Override
        public int getMaxStackSize() {
            return 1;
        }

        @Override
        public int getMaxStackSize(ItemStack stack) {
            return 1;
        }
    }
}
