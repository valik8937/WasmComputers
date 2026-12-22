package com.example.wasmtest.component;

import com.example.wasmtest.ServerLimits;
import com.example.wasmtest.WasmComputersMod;
import com.example.wasmtest.computer.FlashDriveMenu;
import com.example.wasmtest.computer.HardwareInfo;
import com.example.wasmtest.computer.MountedDrive;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraftforge.network.NetworkHooks;

import javax.annotation.Nullable;
import java.util.List;

/**
 * A computer component item (CPU, RAM, GPU, drives, USB flash drive). Tooltips are built
 * from the real hardware constants and server config caps instead of hardcoded numbers.
 */
public class ComponentItem extends Item {
    private static final long MIB = 1024L * 1024L;
    private final ComponentType type;

    public ComponentItem(ComponentType type, Properties properties) {
        super(properties);
        this.type = type;
    }

    public ComponentType getComponentType() {
        return type;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        if (type != ComponentType.FLASH_DRIVE && type != ComponentType.BIOS_FLASH_DRIVE) {
            return InteractionResultHolder.pass(player.getItemInHand(hand));
        }
        if (level.isClientSide) {
            return InteractionResultHolder.success(player.getItemInHand(hand));
        }
        if (player instanceof ServerPlayer serverPlayer) {
            boolean offhand = hand == InteractionHand.OFF_HAND;
            NetworkHooks.openScreen(serverPlayer,
                    new SimpleMenuProvider(
                            (containerId, inventory, p) -> new FlashDriveMenu(containerId, inventory, offhand),
                            Component.translatable("gui.wasmtest.flash.title")),
                    buffer -> buffer.writeBoolean(offhand));
        }
        return InteractionResultHolder.consume(player.getItemInHand(hand));
    }

    @Override
    public void appendHoverText(ItemStack stack, @Nullable Level level, List<Component> tooltip, TooltipFlag flag) {
        MutableComponent line = switch (type) {
            case CPU -> Component.translatable("tooltip." + WasmComputersMod.MODID + ".cpu");
            case RAM -> Component.translatable("tooltip." + WasmComputersMod.MODID + ".ram",
                    HardwareInfo.RAM_STICK_BYTES / MIB,
                    HardwareInfo.RAM_STICK_PAGES,
                    ServerLimits.maxRamBytes() / MIB);
            case GPU -> Component.translatable("tooltip." + WasmComputersMod.MODID + ".gpu");
            case FLASH_DRIVE -> Component.translatable("tooltip." + WasmComputersMod.MODID + ".flash_drive",
                    MountedDrive.capacityFor(ComponentType.FLASH_DRIVE) / MIB);
            case BIOS_FLASH_DRIVE -> Component.translatable("tooltip." + WasmComputersMod.MODID + ".bios_flash_drive",
                    MountedDrive.capacityFor(ComponentType.BIOS_FLASH_DRIVE) / MIB);
            case SSD -> Component.translatable("tooltip." + WasmComputersMod.MODID + ".ssd",
                    MountedDrive.capacityFor(ComponentType.SSD) / MIB);
            case HDD -> Component.translatable("tooltip." + WasmComputersMod.MODID + ".hdd",
                    MountedDrive.capacityFor(ComponentType.HDD) / MIB);
            case RADIO -> Component.translatable("tooltip." + WasmComputersMod.MODID + ".radio_card");
            case INTERNET -> Component.translatable("tooltip." + WasmComputersMod.MODID + ".internet_card",
                    Component.translatable("tooltip." + WasmComputersMod.MODID
                            + (ServerLimits.internetCardEnabled() ? ".internet.enabled" : ".internet.disabled")),
                    com.example.wasmtest.i18n.ModLang.formatBytes(ServerLimits.httpMaxResponseBodyBytes()),
                    ServerLimits.httpTimeoutMillis(),
                    ServerLimits.httpRatePerMinute());
        };
        tooltip.add(line.withStyle(ChatFormatting.GRAY));
    }
}
