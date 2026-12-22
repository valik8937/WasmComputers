package com.example.wasmtest.client;

import com.example.wasmtest.WasmComputersMod;
import com.example.wasmtest.computer.ComputerCaseMenu;
import com.example.wasmtest.computer.TerminalMenu;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;

@Mod.EventBusSubscriber(modid = WasmComputersMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ClientSetup {
    private ClientSetup() {
    }

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            MenuScreens.register(WasmComputersMod.COMPUTER_CASE_MENU.get(), ComputerCaseScreen::new);
            MenuScreens.register(WasmComputersMod.TERMINAL_MENU.get(), TerminalScreen::new);
            MenuScreens.register(WasmComputersMod.FLASH_DRIVE_MENU.get(), FlashDriveScreen::new);
            MenuScreens.register(WasmComputersMod.FLASH_DRIVE_SLOT_MENU.get(), FlashDriveScreen::new);
        });
    }
}
