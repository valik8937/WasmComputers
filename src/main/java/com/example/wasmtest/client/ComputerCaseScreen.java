package com.example.wasmtest.client;

import com.example.wasmtest.WasmComputersMod;
import com.example.wasmtest.computer.ComputerCaseMenu;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;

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
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && isOverPowerButton(mouseX, mouseY)) {
            if (this.minecraft != null && this.minecraft.gameMode != null && this.minecraft.player != null) {
                this.minecraft.gameMode.handleInventoryButtonClick(this.menu.containerId, ComputerCaseMenu.BUTTON_POWER);
            }
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    private boolean isOverPowerButton(double mouseX, double mouseY) {
        double x = mouseX - (this.leftPos + POWER_X);
        double y = mouseY - (this.topPos + POWER_Y);
        return x >= 0 && x < POWER_SIZE && y >= 0 && y < POWER_SIZE;
    }
}
