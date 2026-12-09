package com.example.examplemod.client;

import com.example.examplemod.wasm.WasmRunner;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

/**
 * Simple in-game WebAssembly playground: paste WAT, press Run, read the result.
 */
public class WasmComputerScreen extends Screen {
    private static final Component TITLE = Component.translatable("gui.examplemod.wasm_computer.title");
    private static final String SAMPLE = """
            (module
              (func (export "run") (result i32)
                i32.const 40
                i32.const 2
                i32.add))
            """;
    private static final long TIMEOUT_MILLIS = 5000L;

    private MultiLineEditBox codeBox;
    private List<String> output = List.of("Press \"Sample\" and then \"Run\".");
    private Future<List<String>> pending;
    private long pendingSince;

    public WasmComputerScreen() {
        super(TITLE);
    }

    public static void open() {
        Minecraft.getInstance().setScreen(new WasmComputerScreen());
    }

    @Override
    protected void init() {
        int left = this.width / 2 - 170;
        this.codeBox = new MultiLineEditBox(this.font, left, 30, 340, 110,
                Component.literal("Paste WAT code here"), Component.literal(""));
        this.codeBox.setCharacterLimit(65536);
        this.codeBox.setValue(SAMPLE);
        this.addRenderableWidget(this.codeBox);

        this.addRenderableWidget(Button.builder(Component.literal("Run"), button -> this.runCode())
                .bounds(left, 146, 100, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("Sample"), button -> this.codeBox.setValue(SAMPLE))
                .bounds(left + 120, 146, 100, 20).build());
        this.addRenderableWidget(Button.builder(Component.literal("Clear"), button -> {
            this.codeBox.setValue("");
            this.output = List.of();
        }).bounds(left + 240, 146, 100, 20).build());
    }

    private void runCode() {
        if (this.pending != null) {
            return;
        }
        this.pending = WasmRunner.submit(this.codeBox.getValue());
        this.pendingSince = System.currentTimeMillis();
        this.output = List.of("Running...");
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        this.renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);

        this.collectResult();

        int left = this.width / 2 - 170;
        int top = 176;
        int bottom = Math.min(this.height - 10, top + 56);
        graphics.fill(left, top, left + 340, bottom, 0xA0000000);
        graphics.enableScissor(left + 3, top + 2, left + 337, bottom - 1);
        int y = top + 4;
        for (String line : this.output) {
            if (y > bottom - 10) {
                break;
            }
            int color = line.startsWith("ERROR") ? 0xFF5555 : 0xC8C8C8;
            for (FormattedCharSequence sequence : this.font.split(Component.literal(line), 330)) {
                if (y > bottom - 10) {
                    break;
                }
                graphics.drawString(this.font, sequence, left + 4, y, color);
                y += 10;
            }
        }
        graphics.disableScissor();
    }

    private void collectResult() {
        if (this.pending == null) {
            return;
        }
        if (this.pending.isDone()) {
            try {
                this.output = this.pending.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                this.output = List.of("ERROR: interrupted");
            } catch (ExecutionException e) {
                this.output = List.of("ERROR: " + e.getCause());
            }
            this.pending = null;
        } else if (System.currentTimeMillis() - this.pendingSince > TIMEOUT_MILLIS) {
            this.pending.cancel(true);
            this.pending = null;
            this.output = List.of("ERROR: execution timed out after " + TIMEOUT_MILLIS / 1000 + " seconds");
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
