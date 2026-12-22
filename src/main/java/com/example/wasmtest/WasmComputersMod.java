package com.example.wasmtest;

import com.example.wasmtest.component.ComponentItem;
import com.example.wasmtest.component.ComponentType;
import com.example.wasmtest.computer.ComputerCaseBlock;
import com.example.wasmtest.computer.ComputerCaseBlockEntity;
import com.example.wasmtest.computer.ComputerCaseMenu;
import com.example.wasmtest.computer.FlashDriveMenu;
import com.example.wasmtest.computer.MonitorBlock;
import com.example.wasmtest.computer.TerminalMenu;
import com.example.wasmtest.item.MaterialItem;
import com.example.wasmtest.network.ModNetwork;
import com.mojang.logging.LogUtils;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.extensions.IForgeMenuType;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import org.slf4j.Logger;

@Mod(WasmComputersMod.MODID)
public class WasmComputersMod {
    // Define mod id in a common place for everything to reference
    public static final String MODID = "wasmtest";
    // Directly reference a slf4j logger
    private static final Logger LOGGER = LogUtils.getLogger();

    // Create a Deferred Register to hold Items which will all be registered under the "wasmtest" namespace
    public static final DeferredRegister<Item> ITEMS = DeferredRegister.create(ForgeRegistries.ITEMS, MODID);
    public static final DeferredRegister<Block> BLOCKS = DeferredRegister.create(ForgeRegistries.BLOCKS, MODID);
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITY_TYPES = DeferredRegister.create(ForgeRegistries.BLOCK_ENTITY_TYPES, MODID);
    public static final DeferredRegister<MenuType<?>> MENUS = DeferredRegister.create(ForgeRegistries.MENU_TYPES, MODID);
    public static final DeferredRegister<CreativeModeTab> CREATIVE_TABS = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, MODID);

    // Components (each is a single physical part and does not stack)
    public static final RegistryObject<Item> CPU = ITEMS.register("cpu", () -> new ComponentItem(ComponentType.CPU, new Item.Properties().stacksTo(1)));
    public static final RegistryObject<Item> RAM = ITEMS.register("ram", () -> new ComponentItem(ComponentType.RAM, new Item.Properties().stacksTo(1)));
    public static final RegistryObject<Item> GPU = ITEMS.register("gpu", () -> new ComponentItem(ComponentType.GPU, new Item.Properties().stacksTo(1)));
    public static final RegistryObject<Item> FLASH_DRIVE = ITEMS.register("flash_drive", () -> new ComponentItem(ComponentType.FLASH_DRIVE, new Item.Properties().stacksTo(1)));
    public static final RegistryObject<Item> BIOS_FLASH_DRIVE = ITEMS.register("bios_flash_drive", () -> new ComponentItem(ComponentType.BIOS_FLASH_DRIVE, new Item.Properties().stacksTo(1)));
    public static final RegistryObject<Item> SSD = ITEMS.register("ssd", () -> new ComponentItem(ComponentType.SSD, new Item.Properties().stacksTo(1)));
    public static final RegistryObject<Item> HDD = ITEMS.register("hdd", () -> new ComponentItem(ComponentType.HDD, new Item.Properties().stacksTo(1)));
    public static final RegistryObject<Item> RADIO_CARD = ITEMS.register("radio_card", () -> new ComponentItem(ComponentType.RADIO, new Item.Properties().stacksTo(1)));
    public static final RegistryObject<Item> INTERNET_CARD = ITEMS.register("internet_card", () -> new ComponentItem(ComponentType.INTERNET, new Item.Properties().stacksTo(1)));

    // Crafting materials used to make processors, boards and other chips (not computer parts themselves)
    public static final RegistryObject<Item> SILICON_WAFER = ITEMS.register("silicon_wafer", () -> new MaterialItem("silicon_wafer", new Item.Properties()));
    public static final RegistryObject<Item> HARDWARE_PARTS = ITEMS.register("hardware_parts", () -> new MaterialItem("hardware_parts", new Item.Properties()));
    public static final RegistryObject<Item> GOLD_FOIL = ITEMS.register("gold_foil", () -> new MaterialItem("gold_foil", new Item.Properties()));
    public static final RegistryObject<Item> DIAMOND_NUGGET = ITEMS.register("diamond_nugget", () -> new MaterialItem("diamond_nugget", new Item.Properties()));
    public static final RegistryObject<Item> COPPER_WIRE = ITEMS.register("copper_wire", () -> new MaterialItem("copper_wire", new Item.Properties()));
    public static final RegistryObject<Item> RAW_CIRCUIT_BOARD = ITEMS.register("raw_circuit_board", () -> new MaterialItem("raw_circuit_board", new Item.Properties()));
    public static final RegistryObject<Item> CIRCUIT_BOARD = ITEMS.register("circuit_board", () -> new MaterialItem("circuit_board", new Item.Properties()));
    // Tiered DIP chips crafted around a silicon wafer
    public static final RegistryObject<Item> COMPUTE_T1 = ITEMS.register("compute_t1", () -> new MaterialItem("compute_t1", new Item.Properties()));
    public static final RegistryObject<Item> COMPUTE_T2 = ITEMS.register("compute_t2", () -> new MaterialItem("compute_t2", new Item.Properties()));
    public static final RegistryObject<Item> COMPUTE_T3 = ITEMS.register("compute_t3", () -> new MaterialItem("compute_t3", new Item.Properties()));
    public static final RegistryObject<Item> MEMORY_T1 = ITEMS.register("memory_t1", () -> new MaterialItem("memory_t1", new Item.Properties()));
    public static final RegistryObject<Item> MEMORY_T2 = ITEMS.register("memory_t2", () -> new MaterialItem("memory_t2", new Item.Properties()));
    public static final RegistryObject<Item> MEMORY_T3 = ITEMS.register("memory_t3", () -> new MaterialItem("memory_t3", new Item.Properties()));

    // Blocks + block items
    public static final RegistryObject<Block> COMPUTER_CASE = BLOCKS.register("computer_case", () -> new ComputerCaseBlock(
            BlockBehaviour.Properties.of().mapColor(MapColor.METAL).requiresCorrectToolForDrops().strength(3.5F).sound(SoundType.METAL)));
    public static final RegistryObject<Block> MONITOR = BLOCKS.register("monitor", () -> new MonitorBlock(
            BlockBehaviour.Properties.of().mapColor(MapColor.METAL).requiresCorrectToolForDrops().strength(2.5F).sound(SoundType.METAL)));

    public static final RegistryObject<Item> COMPUTER_CASE_ITEM = ITEMS.register("computer_case",
            () -> new BlockItem(COMPUTER_CASE.get(), new Item.Properties()));
    public static final RegistryObject<Item> MONITOR_ITEM = ITEMS.register("monitor",
            () -> new BlockItem(MONITOR.get(), new Item.Properties()));

    // Block entity + menus
    public static final RegistryObject<BlockEntityType<ComputerCaseBlockEntity>> COMPUTER_CASE_BE = BLOCK_ENTITY_TYPES.register(
            "computer_case",
            () -> BlockEntityType.Builder.of(ComputerCaseBlockEntity::new, COMPUTER_CASE.get()).build(null));

    public static final RegistryObject<MenuType<ComputerCaseMenu>> COMPUTER_CASE_MENU = MENUS.register(
            "computer_case",
            () -> IForgeMenuType.create((containerId, inventory, buffer) ->
                    new ComputerCaseMenu(containerId, inventory, buffer.readBlockPos())));

    public static final RegistryObject<MenuType<TerminalMenu>> TERMINAL_MENU = MENUS.register(
            "terminal",
            () -> IForgeMenuType.create((containerId, inventory, buffer) ->
                    new TerminalMenu(containerId, inventory, buffer.readBlockPos())));

    public static final RegistryObject<MenuType<FlashDriveMenu>> FLASH_DRIVE_MENU = MENUS.register(
            "flash_drive",
            () -> IForgeMenuType.create((containerId, inventory, buffer) ->
                    new FlashDriveMenu(containerId, inventory, buffer.readBoolean())));

    public static final RegistryObject<MenuType<FlashDriveMenu>> FLASH_DRIVE_SLOT_MENU = MENUS.register(
            "flash_drive_slot",
            () -> IForgeMenuType.create((containerId, inventory, buffer) ->
                    new FlashDriveMenu(containerId, inventory, buffer.readBlockPos(), buffer.readVarInt())));

    // Dedicated creative tab for everything in this mod
    public static final RegistryObject<CreativeModeTab> MAIN_TAB = CREATIVE_TABS.register("main", () -> CreativeModeTab.builder()
            .title(Component.translatable("itemGroup." + MODID))
            .icon(() -> new ItemStack(COMPUTER_CASE_ITEM.get()))
            .withTabsBefore(CreativeModeTabs.COMBAT)
            .displayItems((parameters, output) -> {
                output.accept(COMPUTER_CASE_ITEM.get());
                output.accept(MONITOR_ITEM.get());
                output.accept(CPU.get());
                output.accept(RAM.get());
                output.accept(GPU.get());
                output.accept(FLASH_DRIVE.get());
                output.accept(BIOS_FLASH_DRIVE.get());
                output.accept(SSD.get());
                output.accept(HDD.get());
                output.accept(RADIO_CARD.get());
                output.accept(INTERNET_CARD.get());
                output.accept(SILICON_WAFER.get());
                output.accept(HARDWARE_PARTS.get());
                output.accept(GOLD_FOIL.get());
                output.accept(DIAMOND_NUGGET.get());
                output.accept(COPPER_WIRE.get());
                output.accept(RAW_CIRCUIT_BOARD.get());
                output.accept(CIRCUIT_BOARD.get());
                output.accept(COMPUTE_T1.get());
                output.accept(COMPUTE_T2.get());
                output.accept(COMPUTE_T3.get());
                output.accept(MEMORY_T1.get());
                output.accept(MEMORY_T2.get());
                output.accept(MEMORY_T3.get());
                    })
            .build());

    public WasmComputersMod() {
        IEventBus modEventBus = FMLJavaModLoadingContext.get().getModEventBus();

        // Register the commonSetup method for modloading
        modEventBus.addListener(this::commonSetup);

        // Register the Deferred Registers to the mod event bus
        ITEMS.register(modEventBus);
        BLOCKS.register(modEventBus);
        BLOCK_ENTITY_TYPES.register(modEventBus);
        MENUS.register(modEventBus);
        CREATIVE_TABS.register(modEventBus);

        ModNetwork.register();

        // Register ourselves for server and other game events we are interested in
        MinecraftForge.EVENT_BUS.register(this);

        // Register our mod's ForgeConfigSpec so that Forge can create and load the config file for us
        ModLoadingContext.get().registerConfig(ModConfig.Type.SERVER, Config.SPEC);
    }

    private void commonSetup(final FMLCommonSetupEvent event) {
        LOGGER.info("WasmComputers common setup");
    }

    // You can use SubscribeEvent and let the Event Bus discover methods to call
    @SubscribeEvent
    public void onServerStarting(ServerStartingEvent event) {
        LOGGER.info("WasmComputers: server starting");
    }
}
