package com.example.wasmtest.client;

import com.example.wasmtest.WasmComputersMod;
import com.example.wasmtest.component.ComponentItem;
import com.example.wasmtest.component.ComponentType;
import com.example.wasmtest.computer.ComputerCaseMenu;
import com.example.wasmtest.network.ModNetwork;
import com.example.wasmtest.network.OpenFlashDrivePacket;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * Renders the OpenComputers-style motherboard GUI and handles the power button.
 */
public class ComputerCaseScreen extends AbstractContainerScreen<ComputerCaseMenu> {
    private static final ResourceLocation TEXTURE = new ResourceLocation(WasmComputersMod.MODID, "textures/gui/computer_case_gui.png");
    private static final ResourceLocation POWER_BUTTON = new ResourceLocation(WasmComputersMod.MODID, "textures/gui/power_button.png");
    private static final int POWER_X = 12;
    private static final int POWER_Y = 14;
    private static final int POWER_SIZE = 20;

    private static final String[] SLOT_LABELS = {
            "gui.wasmtest.slot.cpu",
            "gui.wasmtest.slot.ram",
            "gui.wasmtest.slot.ram",
            "gui.wasmtest.slot.gpu",
            "gui.wasmtest.slot.ssd",
            "gui.wasmtest.slot.hdd",
            "gui.wasmtest.slot.flash",
            "gui.wasmtest.slot.expansion",
            "gui.wasmtest.slot.peripheral"
    };

    public ComputerCaseScreen(ComputerCaseMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
        this.imageWidth = 176;
        this.imageHeight = 166;
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float partialTick, int mouseX, int mouseY) {
        graphics.blit(TEXTURE, this.leftPos, this.topPos, 0, 0, this.imageWidth, this.imageHeight);

        boolean powered = this.menu.isPowered();
        boolean hovered = isOverPowerButton(mouseX, mouseY);
        float u = powered ? 20.0F : 0.0F;
        float v = hovered ? 20.0F : 0.0F;
        graphics.blit(POWER_BUTTON, this.leftPos + POWER_X, this.topPos + POWER_Y,
                POWER_SIZE, POWER_SIZE, u, v, POWER_SIZE, POWER_SIZE, 40, 40);
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        // The texture is text-free for localization; tooltips describe every slot.
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);

        if (isOverPowerButton(mouseX, mouseY)) {
            Component tooltip = Component.translatable(this.menu.isPowered()
                    ? "gui.wasmtest.power.turn_off"
                    : "gui.wasmtest.power.turn_on");
            graphics.renderTooltip(this.font, tooltip, mouseX, mouseY);
        } else if (this.hoveredSlot != null
                && this.hoveredSlot.index < ComputerCaseMenu.MACHINE_SLOTS
                && this.hoveredSlot.getItem().isEmpty()) {
            graphics.renderTooltip(this.font, Component.translatable(SLOT_LABELS[this.hoveredSlot.index]), mouseX, mouseY);
        } else {
            // Vanilla AbstractContainerScreen does not draw item tooltips by itself (1.20.1),
            // so delegate to the standard helper for hovered items in machine and player slots.
            this.renderTooltip(graphics, mouseX, mouseY);
        }

        if (this.hoveredSlot != null && this.hoveredSlot.index < ComputerCaseMenu.MACHINE_SLOTS
                && isFlashDrive(this.hoveredSlot.getItem())) {
            graphics.drawString(this.font,
                    Component.translatable("gui.wasmtest.slot.open_flash").getString(),
                    this.leftPos, this.topPos + this.imageHeight + 4, 0xFF7FE7F2, false);
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && isOverPowerButton(mouseX, mouseY)) {
            if (this.minecraft != null && this.minecraft.gameMode != null && this.minecraft.player != null) {
                this.minecraft.gameMode.handleInventoryButtonClick(this.menu.containerId, ComputerCaseMenu.BUTTON_POWER);
            }
            return true;
        }
        if (button == 1 && this.menu.getCarried().isEmpty()) {
            int flashSlot = flashSlotAt(mouseX, mouseY);
            if (flashSlot >= 0) {
                ModNetwork.sendToServer(new OpenFlashDrivePacket(this.menu.containerId, flashSlot));
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private static boolean isFlashDrive(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !(stack.getItem() instanceof ComponentItem componentItem)) {
            return false;
        }
        ComponentType type = componentItem.getComponentType();
        return type == ComponentType.FLASH_DRIVE || type == ComponentType.BIOS_FLASH_DRIVE;
    }

    private int flashSlotAt(double mouseX, double mouseY) {
        for (int index = 0; index < ComputerCaseMenu.MACHINE_SLOTS && index < this.menu.slots.size(); index++) {
            Slot slot = this.menu.slots.get(index);
            if (slot == null || !isFlashDrive(slot.getItem())) {
                continue;
            }
            double x = mouseX - (this.leftPos + slot.x);
            double y = mouseY - (this.topPos + slot.y);
            if (x >= 0.0D && x < 16.0D && y >= 0.0D && y < 16.0D) {
                return index;
            }
        }
        return -1;
    }

    private boolean isOverPowerButton(double mouseX, double mouseY) {
        double x = mouseX - (this.leftPos + POWER_X);
        double y = mouseY - (this.topPos + POWER_Y);
        return x >= 0 && x < POWER_SIZE && y >= 0 && y < POWER_SIZE;
    }
}
