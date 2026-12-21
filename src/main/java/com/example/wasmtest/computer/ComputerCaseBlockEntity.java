package com.example.wasmtest.computer;

import com.example.wasmtest.WasmComputersMod;
import com.example.wasmtest.component.ComponentItem;
import com.example.wasmtest.component.ComponentType;
import com.example.wasmtest.i18n.ModLang;
import com.example.wasmtest.network.ModNetwork;
import com.example.wasmtest.network.OpenEditorPacket;
import com.example.wasmtest.network.TerminalSyncPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * The computer case: holds the hardware components, powers the machine, runs the WASM
 * programs asynchronously and keeps the terminal transcript. Every installed storage
 * component carries its filesystem in {@code <world>/wasm_data/<uuid>/}; those drives are
 * automatically mounted under {@code /mnt/<name>} by {@link ComputerFilesystem}.
 */
public class ComputerCaseBlockEntity extends BlockEntity implements Container {
    public static final int SLOT_COUNT = 9;
    public static final int SLOT_CPU = 0;
    public static final int SLOT_RAM1 = 1;
    public static final int SLOT_RAM2 = 2;
    public static final int SLOT_GPU = 3;
    public static final int SLOT_SSD = 4;
    public static final int SLOT_HDD = 5;
    public static final int SLOT_FLASH = 6;
    public static final int SLOT_EXPANSION = 7;
    /** Second peripheral bay: storage, a radio card, or an internet card. */
    public static final int SLOT_PERIPHERAL_2 = 8;

    /** How many trailing terminal lines are sent to open terminals. */
    public static final int MAX_SYNC_LINES = 120;
    /** Bounded worker pool shared by all computer cases. */
    public static final int PROGRAM_WORKERS = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
    public static final int PROGRAM_QUEUE_CAPACITY = 32;

    private static final Logger LOGGER = LoggerFactory.getLogger(ComputerCaseBlockEntity.class);

    private static final ExecutorService PROGRAM_EXECUTOR = new ThreadPoolExecutor(
            PROGRAM_WORKERS,
            PROGRAM_WORKERS,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(PROGRAM_QUEUE_CAPACITY),
            runnable -> {
                Thread thread = new Thread(runnable, "wasm-computer");
                thread.setDaemon(true);
                return thread;
            },
            new ThreadPoolExecutor.AbortPolicy());

    private final NonNullList<ItemStack> items = NonNullList.withSize(SLOT_COUNT, ItemStack.EMPTY);
    private final Map<Integer, MountedDrive> drivesBySlot = new LinkedHashMap<>();
    private RadioDevice radioDevice;
    private NetDevice netDevice;
    private final ComputerFilesystem filesystem = new ComputerFilesystem();
    private final TerminalBuffer terminal = new TerminalBuffer();
    private final Set<ServerPlayer> viewers = new HashSet<>();

    private boolean powered;
    private volatile boolean busy;
    private volatile boolean pendingSync;
    private volatile int runGeneration;
    private boolean drivesPendingLoad;
    private int syncCooldown;
    private RunGuard activeGuard;
    private ExecutionSession session;
    private Future<?> runningTask;

    public ComputerCaseBlockEntity(BlockPos pos, BlockState state) {
        super(WasmComputersMod.COMPUTER_CASE_BE.get(), pos, state);
    }

    /**
     * Slot-aware validation. Expansion bays accept an additional storage drive, a radio
     * card, or an internet card — never a CPU/RAM/GPU/BIOS part — so a misplaced module
     * can never count as boot hardware.
     */
    public static boolean isValidForSlot(int slot, ItemStack stack) {
        if (stack.isEmpty()) {
            return true;
        }
        if (!(stack.getItem() instanceof ComponentItem componentItem)) {
            return false;
        }
        ComponentType type = componentItem.getComponentType();
        return switch (slot) {
            case SLOT_CPU -> type == ComponentType.CPU;
            case SLOT_RAM1, SLOT_RAM2 -> type == ComponentType.RAM;
            case SLOT_GPU -> type == ComponentType.GPU;
            case SLOT_SSD -> type == ComponentType.SSD;
            case SLOT_HDD -> type == ComponentType.HDD;
            case SLOT_FLASH -> type == ComponentType.BIOS_FLASH_DRIVE || type == ComponentType.FLASH_DRIVE;
            case SLOT_EXPANSION, SLOT_PERIPHERAL_2 -> type == ComponentType.SSD || type == ComponentType.HDD
                    || type == ComponentType.FLASH_DRIVE || type == ComponentType.RADIO
                    || type == ComponentType.INTERNET;
            default -> false;
        };
    }

    /**
     * Hardware counts are derived slot-by-slot, ignoring components in slots they are not
     * valid for (for example an NBT-injected RAM item inside the expansion bay).
     */
    public HardwareInfo hardware() {
        int cpu = 0;
        int ram = 0;
        int gpu = 0;
        int ssd = 0;
        int hdd = 0;
        int flash = 0;
        int biosFlash = 0;
        for (int slot = 0; slot < SLOT_COUNT; slot++) {
            ItemStack stack = items.get(slot);
            if (stack.isEmpty() || !isValidForSlot(slot, stack)) {
                continue;
            }
            if (!(stack.getItem() instanceof ComponentItem componentItem)) {
                continue;
            }
            switch (componentItem.getComponentType()) {
                case CPU -> cpu++;
                case RAM -> ram++;
                case GPU -> gpu++;
                case SSD -> ssd++;
                case HDD -> hdd++;
                case FLASH_DRIVE -> flash++;
                case BIOS_FLASH_DRIVE -> biosFlash++;
                case RADIO, INTERNET -> {
                    // Peripheral cards are exposed on the device bus, not as boot hardware.
                }
            }
        }
        return new HardwareInfo(cpu, ram, gpu, ssd, hdd, flash, biosFlash);
    }

    public boolean isPowered() {
        return powered;
    }

    public boolean isBusy() {
        return busy;
    }

    public TerminalBuffer getTerminalBuffer() {
        return terminal;
    }

    public ComputerFilesystem getFilesystem() {
        return filesystem;
    }

    // ------------------------------------------------------------------
    // Drives and mounts
    // ------------------------------------------------------------------

    private Path dataRoot() {
        if (level instanceof ServerLevel serverLevel) {
            MinecraftServer server = serverLevel.getServer();
            if (server != null) {
                return server.getWorldPath(LevelResource.ROOT).resolve(DriveStorage.DATA_DIRECTORY);
            }
        }
        if (level != null && level.getServer() != null) {
            return level.getServer().getWorldPath(LevelResource.ROOT).resolve(DriveStorage.DATA_DIRECTORY);
        }
        return null;
    }

    private void loadDrivesFromItems() {
        DriveStorage.releaseOwner(this);
        drivesBySlot.clear();
        Path root = dataRoot();
        if (root == null) {
            drivesPendingLoad = true;
            applyMounts();
            return;
        }
        drivesPendingLoad = false;
        for (int slot = 0; slot < SLOT_COUNT; slot++) {
            ItemStack stack = items.get(slot);
            if (stack.isEmpty() || !(stack.getItem() instanceof ComponentItem componentItem)
                    || !isValidForSlot(slot, stack)) {
                continue;
            }
            ComponentType type = componentItem.getComponentType();
            if (!MountedDrive.isStorage(type)) {
                continue;
            }
            VirtualFileSystem driveFs;
            try {
                driveFs = DriveStorage.loadForOwner(stack, type, root, this, slot);
            } catch (RuntimeException e) {
                LOGGER.error("Failed to load drive in slot {} of computer at {}; mounting a fresh drive",
                        slot, worldPosition, e);
                driveFs = DriveStorage.loadFromBlob(null, type);
            }
            drivesBySlot.put(slot, new MountedDrive(slot, type, driveFs));
        }
        applyMounts();
    }

    private void applyMounts() {
        filesystem.setDrives(drivesBySlot.values());
    }

    // ------------------------------------------------------------------
    // Peripheral cards (radio / internet) from the expansion bays
    // ------------------------------------------------------------------

    /**
     * Returns this computer's peripheral-card devices for the next program launch,
     * creating (or removing) the persistent radio/net devices to match the installed
     * cards. The radio subscribes to the shared world bus under a position-based
     * callsign, so computers in the same world can talk packet-by-packet.
     */
    private List<PeripheralDevice> guestPeripherals() {
        boolean hasRadio = false;
        boolean hasNet = false;
        for (int slot : List.of(SLOT_EXPANSION, SLOT_PERIPHERAL_2)) {
            ItemStack stack = items.get(slot);
            if (stack.isEmpty() || !isValidForSlot(slot, stack)
                    || !(stack.getItem() instanceof ComponentItem componentItem)) {
                continue;
            }
            if (componentItem.getComponentType() == ComponentType.RADIO) {
                hasRadio = true;
            } else if (componentItem.getComponentType() == ComponentType.INTERNET) {
                hasNet = true;
            }
        }
        List<PeripheralDevice> extra = new ArrayList<>();
        if (hasRadio) {
            if (radioDevice == null) {
                String callsign = "pc@" + worldPosition.getX() + "," + worldPosition.getY()
                        + "," + worldPosition.getZ();
                radioDevice = new RadioDevice(RadioBus.GLOBAL, callsign);
            }
            extra.add(radioDevice);
        } else if (radioDevice != null) {
            radioDevice.close();
            radioDevice = null;
        }
        if (hasNet) {
            if (netDevice == null) {
                netDevice = new NetDevice();
            }
            extra.add(netDevice);
        } else if (netDevice != null) {
            netDevice.close();
            netDevice = null;
        }
        return extra;
    }

    /** Unregisters radio/internet devices (power off, unload, block broken). */
    private void releasePeripherals() {
        if (radioDevice != null) {
            radioDevice.close();
            radioDevice = null;
        }
        if (netDevice != null) {
            netDevice.close();
            netDevice = null;
        }
    }

    private void flushDrive(int slot) {
        MountedDrive drive = drivesBySlot.get(slot);
        if (drive == null || !drive.filesystem().isDirty()) {
            return;
        }
        ItemStack stack = items.get(slot);
        Path root = dataRoot();
        if (!stack.isEmpty() && stack.getItem() instanceof ComponentItem componentItem
                && componentItem.getComponentType() == drive.type() && root != null) {
            DriveStorage.save(stack, drive.filesystem(), root);
        } else if (root == null) {
            // World path unavailable (for example during unload); keep the dirty flag so a
            // later save can still persist the image.
            return;
        } else {
            drive.filesystem().clearDirty();
        }
    }

    /** Writes every dirty in-memory drive filesystem back into the world data directory. */
    private boolean flushDirtyDrives() {
        boolean saved = false;
        Path root = dataRoot();
        for (Map.Entry<Integer, MountedDrive> entry : drivesBySlot.entrySet()) {
            MountedDrive drive = entry.getValue();
            if (!drive.filesystem().isDirty()) {
                continue;
            }
            if (root == null) {
                return false;
            }
            ItemStack stack = items.get(entry.getKey());
            if (!stack.isEmpty() && stack.getItem() instanceof ComponentItem componentItem
                    && componentItem.getComponentType() == drive.type()) {
                if (DriveStorage.save(stack, drive.filesystem(), root)) {
                    saved = true;
                }
            } else {
                drive.filesystem().clearDirty();
            }
        }
        return saved;
    }

    // ------------------------------------------------------------------
    // Tick + synchronization
    // ------------------------------------------------------------------

    public void serverTick() {
        if (level == null || level.isClientSide) {
            return;
        }
        if (drivesPendingLoad && dataRoot() != null) {
            loadDrivesFromItems();
            pendingSync = true;
        }
        if (flushDirtyDrives()) {
            setChanged();
        }
        // Output produced by a background program is streamed at most every second tick
        // so a chatty program cannot flood the network connection.
        if (pendingSync) {
            if (++syncCooldown >= 2) {
                syncToViewers();
            }
        } else {
            syncCooldown = 0;
        }
    }

    public void addViewer(ServerPlayer player) {
        if (level == null || level.isClientSide) {
            return;
        }
        viewers.add(player);
        ModNetwork.sendToPlayer(player, buildSyncPacket());
    }

    public void removeViewer(ServerPlayer player) {
        viewers.remove(player);
    }

    private TerminalSyncPacket buildSyncPacket() {
        List<String> all = terminal.lines();
        List<String> lines = all.size() > MAX_SYNC_LINES ? all.subList(all.size() - MAX_SYNC_LINES, all.size()) : all;
        return new TerminalSyncPacket(worldPosition, powered, busy,
                filesystem.usedBytes(), filesystem.capacityBytes(), filesystem.cwd(), List.copyOf(lines));
    }

    private void syncToViewers() {
        pendingSync = false;
        syncCooldown = 0;
        if (level == null || level.isClientSide || viewers.isEmpty()) {
            return;
        }
        TerminalSyncPacket packet = buildSyncPacket();
        Iterator<ServerPlayer> iterator = viewers.iterator();
        while (iterator.hasNext()) {
            ServerPlayer viewer = iterator.next();
            if (viewer.hasDisconnected() || viewer.isRemoved()
                    || !(viewer.containerMenu instanceof TerminalMenu menu)
                    || !menu.getCasePos().equals(worldPosition)) {
                iterator.remove();
                continue;
            }
            ModNetwork.sendToPlayer(viewer, packet);
        }
    }

    // ------------------------------------------------------------------
    // Power + shell
    // ------------------------------------------------------------------

    public void togglePower(ServerPlayer player) {
        if (powered) {
            powerOff();
        } else {
            powerOn(player);
        }
    }

    public void powerOn(ServerPlayer player) {
        if (powered) {
            return;
        }
        if (drivesPendingLoad && dataRoot() != null) {
            loadDrivesFromItems();
        }
        HardwareInfo info = hardware();
        List<String> missing = info.missingForBoot();
        if (!missing.isEmpty()) {
            if (player != null) {
                player.displayClientMessage(
                        Component.translatable("message." + WasmComputersMod.MODID + ".missing_hardware", String.join(", ", missing)),
                        false);
            }
            if (info.biosFlash() < 1) {
                terminal.println(ModLang.tr("terminal.wasmtest.boot.missing_bios"));
            }
            pendingSync = true;
            return;
        }
        powered = true;
        ensureSession();
        startBoot();
        setChanged();
        pendingSync = true;
        syncToViewers();
    }

    public void powerOff() {
        boolean wasPowered = powered;
        powered = false;
        runGeneration++;
        cancelTask();
        closeSession();
        releasePeripherals();
        if (flushDirtyDrives() || wasPowered) {
            setChanged();
        }
        if (wasPowered) {
            pendingSync = true;
            syncToViewers();
        }
    }

    private void reboot() {
        if (!powered) {
            return;
        }
        runGeneration++;
        cancelTask();
        closeSession();
        ensureSession();
        flushDirtyDrives();
        terminal.clear();
        startBoot();
        setChanged();
        pendingSync = true;
        syncToViewers();
    }

    private ExecutionSession ensureSession() {
        if (session == null) {
            session = new ExecutionSession(HostAbi.CPU_SPIN_LIMIT_MS, this::schedulePowerRequest);
        }
        return session;
    }

    private void closeSession() {
        if (session != null) {
            session.close();
            session = null;
        }
    }

    /**
     * Handles {@code sys_power} from a guest. The request runs on the server thread because
     * powering off/rebooting cancels the current run and mutates the block entity.
     */
    private void schedulePowerRequest(int command) {
        if (command != HostAbi.POWER_SHUTDOWN && command != HostAbi.POWER_REBOOT) {
            return;
        }
        MinecraftServer server = level != null ? level.getServer() : null;
        if (server == null) {
            return;
        }
        server.execute(() -> {
            if (command == HostAbi.POWER_SHUTDOWN) {
                powerOff();
            } else if (command == HostAbi.POWER_REBOOT) {
                reboot();
            }
        });
    }

    private void startBoot() {
        ComputerFilesystem.BiosBoot bootInfo = filesystem.findBiosBoot();
        terminal.clear();
        filesystem.clearTmpfs();
        filesystem.setCwd(filesystem.homePath());
        if (bootInfo == null) {
            cancelTask();
            runGeneration++;
            terminal.println(ModLang.tr("terminal.wasmtest.boot.title"));
            terminal.println(ModLang.tr("terminal.wasmtest.boot.missing_bios"));
            terminal.println(ModLang.tr("terminal.wasmtest.boot.shell_available"));
            terminal.println(ModLang.tr("terminal.wasmtest.boot.type_help"));
            busy = false;
            pendingSync = true;
            return;
        }
        if (bootInfo.coreWasm()) {
            launch(bootInfo.code(), "core.wasm", List.of("boot"));
        } else {
            launch(bootInfo.code(), "boot.wat", List.of("boot.wat"));
        }
    }

    /**
     * Commands the host itself handles instead of delegating to core.wasm: power control
     * (no power syscall), the editor opener, screen clearing and hardware sysinfo.
     */
    private static boolean isHostSideCommand(String line) {
        int end = line.length();
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ' || c == '\t') {
                end = i;
                break;
            }
        }
        String first = line.substring(0, end).toLowerCase(java.util.Locale.ROOT);
        return switch (first) {
            case "reboot", "restart", "shutdown", "poweroff", "halt",
                 "micro", "edit", "nano", "clear", "cls", "sysinfo", "components" -> true;
            default -> false;
        };
    }

    public void handleCommand(String rawLine) {
        handleCommand(rawLine, null);
    }

    public void handleCommand(String rawLine, ServerPlayer player) {
        if (level == null || level.isClientSide) {
            return;
        }
        if (!powered) {
            pendingSync = true;
            syncToViewers();
            return;
        }
        if (busy) {
            terminal.println(ModLang.tr("terminal.wasmtest.busy"));
            pendingSync = true;
            setChanged();
            syncToViewers();
            return;
        }
        String line = rawLine == null ? "" : rawLine.trim();
        terminal.println("> " + line);
        // Commands live in /mnt/bios/core.wasm (BusyBox-style): the host only launches
        // `sh <line>` through the normal async runner. Power commands, the editor
        // opener, screen clearing and sysinfo stay host-side, and drives without a
        // core.wasm (legacy boot.wat BIOS) keep using the Java shell as a fallback.
        if (!line.isEmpty() && !isHostSideCommand(line)) {
            ComputerFilesystem.BiosBoot bootInfo = filesystem.findBiosBoot();
            if (bootInfo != null && bootInfo.coreWasm()) {
                launch(bootInfo.code(), "core.wasm", List.of("sh", line));
                setChanged();
                pendingSync = true;
                syncToViewers();
                return;
            }
        }
        Shell.Outcome outcome = Shell.execute(line, hardware(), filesystem, terminal);
        switch (outcome.kind()) {
            case HANDLED -> {
                flushDirtyDrives();
                setChanged();
                pendingSync = true;
                syncToViewers();
            }
            case RUN -> {
                launch(outcome.code(), outcome.name(), outcome.args());
                setChanged();
                pendingSync = true;
                syncToViewers();
            }
            case POWER_OFF -> {
                terminal.println(ModLang.tr("terminal.wasmtest.powering_off"));
                powerOff();
            }
            case REBOOT -> {
                terminal.println(ModLang.tr("terminal.wasmtest.rebooting"));
                reboot();
            }
            case OPEN_EDITOR -> {
                openEditor(player, outcome.editPath());
                flushDirtyDrives();
                setChanged();
                pendingSync = true;
                syncToViewers();
            }
        }
    }

    private void openEditor(ServerPlayer player, String path) {
        if (player == null || path == null) {
            return;
        }
        if (!(player.containerMenu instanceof TerminalMenu menu) || !menu.stillValid(player)) {
            return;
        }
        byte[] data = filesystem.readFile(path);
        String content;
        boolean readOnly = false;
        if (data == null) {
            // New files start empty: no default/template code is inserted.
            content = "";
        } else if (EditorLimits.isBinary(data)) {
            // Binary files (\0asm magic or NUL bytes) are shown as read-only info instead
            // of editable text, so saving can never corrupt them.
            content = EditorLimits.binaryInfo(data);
            readOnly = true;
        } else {
            if (data.length > EditorLimits.MAX_BYTES) {
                terminal.println(ModLang.tr("terminal.wasmtest.editor.too_large", path,
                        ModLang.formatBytes(EditorLimits.MAX_BYTES)));
                return;
            }
            content = new String(data, StandardCharsets.UTF_8)
                    .replace("\r\n", "\n").replace('\r', '\n');
        }
        byte[] contentBytes = content.getBytes(StandardCharsets.UTF_8);
        if (contentBytes.length > EditorLimits.MAX_BYTES) {
            terminal.println(ModLang.tr("terminal.wasmtest.editor.too_large", path,
                    ModLang.formatBytes(EditorLimits.MAX_BYTES)));
            return;
        }
        UUID transferId = UUID.randomUUID();
        for (OpenEditorPacket packet : OpenEditorPacket.split(menu.containerId, transferId, path, content, readOnly)) {
            ModNetwork.sendToPlayer(player, packet);
        }
    }

    /**
     * Saves an editor file onto the currently mounted filesystem (relative names resolve
     * against the shell working directory).
     *
     * @return {@code null} on success, otherwise a human readable error.
     */
    public String saveProgram(String rawName, String code) {
        String name = VirtualFileSystem.editorFileName(rawName);
        if (name.length() > EditorLimits.MAX_NAME_CHARS) {
            return ModLang.tr("terminal.wasmtest.editor.name_too_long", EditorLimits.MAX_NAME_CHARS);
        }
        String text = code == null ? "" : code;
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > EditorLimits.MAX_BYTES) {
            return ModLang.tr("terminal.wasmtest.editor.too_large", name,
                    ModLang.formatBytes(EditorLimits.MAX_BYTES));
        }
        String error = filesystem.writeFile(name, bytes);
        if (error != null) {
            return error;
        }
        String resolved = filesystem.resolve(name);
        flushDirtyDrives();
        if (powered) {
            terminal.println(ModLang.tr("terminal.wasmtest.editor.saved", resolved, bytes.length));
            pendingSync = true;
            syncToViewers();
        }
        setChanged();
        return null;
    }

    // ------------------------------------------------------------------
    // Program execution
    // ------------------------------------------------------------------

    private void cancelTask() {
        RunGuard guard = activeGuard;
        activeGuard = null;
        if (guard != null) {
            // Waits for an in-flight host call to finish, then blocks any further host call.
            guard.cancel();
        }
        if (runningTask != null) {
            runningTask.cancel(true);
            runningTask = null;
        }
        busy = false;
    }

    private void launch(byte[] code, String name, List<String> args) {
        cancelTask();
        int generation = ++runGeneration;
        RunGuard guard = new RunGuard(generation, () -> runGeneration);
        activeGuard = guard;
        busy = true;
        pendingSync = true;

        final MinecraftServer server = level != null ? level.getServer() : null;
        if (server == null) {
            activeGuard = null;
            busy = false;
            terminal.println(ModLang.tr("terminal.wasmtest.error.server_unavailable"));
            pendingSync = true;
            return;
        }

        ComputerRuntime.ExecutionLimits limits =
                ComputerRuntime.ExecutionLimits.pages(hardware().ramPages());
        final List<PeripheralDevice> peripherals = guestPeripherals();
        final ExecutionSession launchSession = ensureSession();
        Future<?> future;
        try {
            future = PROGRAM_EXECUTOR.submit(() -> {
                ComputerRuntime.RunResult result;
                try {
                    result = ComputerRuntime.execute(name, code, args, filesystem, text -> {
                        if (generation == runGeneration && guard.isActive()) {
                            terminal.write(text);
                            pendingSync = true;
                        }
                    }, limits, guard, peripherals, launchSession);
                } catch (Throwable t) {
                    result = ComputerRuntime.RunResult.failure(
                            t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
                }
                final ComputerRuntime.RunResult finalResult = result;
                server.execute(() -> finishProgram(generation, name, finalResult, guard));
            });
        } catch (RejectedExecutionException e) {
            activeGuard = null;
            busy = false;
            terminal.println(ModLang.tr("terminal.wasmtest.error.queue_unavailable"));
            pendingSync = true;
            return;
        }

        runningTask = future;
    }

    private void finishProgram(int generation, String name, ComputerRuntime.RunResult result,
                               RunGuard guard) {
        if (generation != runGeneration) {
            return;
        }
        runningTask = null;
        if (activeGuard == guard) {
            activeGuard = null;
        }
        busy = false;
        flushDirtyDrives();
        if (powered) {
            terminal.ensureNewline();
            if (result.timedOut() || result.interrupted()) {
                terminal.println(ModLang.tr("terminal.wasmtest.error.timeout", name));
            } else if (!result.ok()) {
                String error = result.error() == null
                        ? ModLang.tr("terminal.wasmtest.error.unknown_failure")
                        : result.error();
                terminal.println(ModLang.tr("terminal.wasmtest.error.program_failed", name, error));
            }
        }
        pendingSync = true;
        setChanged();
        syncToViewers();
    }

    // ------------------------------------------------------------------
    // Persistence
    // ------------------------------------------------------------------

    @Override
    protected void saveAdditional(CompoundTag tag) {
        super.saveAdditional(tag);
        flushDirtyDrives();
        tag.putBoolean("Powered", powered);
        tag.putString("Terminal", terminal.serialize());
        tag.putString("WorkingDir", filesystem.cwd());
        ContainerHelper.saveAllItems(tag, items);
    }

    @Override
    public void load(CompoundTag tag) {
        super.load(tag);
        powered = tag.getBoolean("Powered");
        terminal.deserialize(tag.getString("Terminal"));
        items.clear();
        ContainerHelper.loadAllItems(tag, items);
        loadDrivesFromItems();
        if (tag.contains("WorkingDir")) {
            filesystem.setCwd(tag.getString("WorkingDir"));
        } else {
            filesystem.setCwd(filesystem.homePath());
        }
        busy = false;
        pendingSync = false;
    }

    @Override
    public void setRemoved() {
        flushDirtyDrives();
        runGeneration++;
        cancelTask();
        closeSession();
        releasePeripherals();
        DriveStorage.releaseOwner(this);
        viewers.clear();
        super.setRemoved();
    }

    public void dropContents(Level level, BlockPos pos) {
        flushDirtyDrives();
        Containers.dropContents(level, pos, this);
        clearContent();
        releasePeripherals();
        DriveStorage.releaseOwner(this);
    }

    // ------------------------------------------------------------------
    // Container
    // ------------------------------------------------------------------

    private void handleHardwareRemovalWhilePowered() {
        if (powered && !hardware().canBoot()) {
            powerOff();
        }
    }

    @Override
    public int getContainerSize() {
        return SLOT_COUNT;
    }

    @Override
    public boolean isEmpty() {
        for (ItemStack stack : items) {
            if (!stack.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public ItemStack getItem(int slot) {
        return slot >= 0 && slot < SLOT_COUNT ? items.get(slot) : ItemStack.EMPTY;
    }

    @Override
    public ItemStack removeItem(int slot, int amount) {
        if (slot < 0 || slot >= SLOT_COUNT) {
            return ItemStack.EMPTY;
        }
        flushDrive(slot);
        DriveStorage.releaseSlot(this, slot);
        ItemStack removed = ContainerHelper.removeItem(items, slot, amount);
        if (!removed.isEmpty()) {
            if (items.get(slot).isEmpty() && drivesBySlot.remove(slot) != null) {
                applyMounts();
                pendingSync = true;
                handleHardwareRemovalWhilePowered();
            }
            setChanged();
        }
        return removed;
    }

    @Override
    public ItemStack removeItemNoUpdate(int slot) {
        if (slot < 0 || slot >= SLOT_COUNT) {
            return ItemStack.EMPTY;
        }
        flushDrive(slot);
        DriveStorage.releaseSlot(this, slot);
        ItemStack removed = ContainerHelper.takeItem(items, slot);
        if (!removed.isEmpty()) {
            if (drivesBySlot.remove(slot) != null) {
                applyMounts();
                pendingSync = true;
                handleHardwareRemovalWhilePowered();
            }
        }
        return removed;
    }

    @Override
    public void setItem(int slot, ItemStack stack) {
        if (slot < 0 || slot >= SLOT_COUNT) {
            return;
        }
        flushDrive(slot);
        DriveStorage.releaseSlot(this, slot);
        if (!stack.isEmpty() && stack.getCount() > 1) {
            stack = stack.copyWithCount(1);
        }
        items.set(slot, stack);
        MountedDrive previous = drivesBySlot.remove(slot);
        MountedDrive installed = null;
        if (!stack.isEmpty() && stack.getItem() instanceof ComponentItem componentItem
                && isValidForSlot(slot, stack)) {
            ComponentType type = componentItem.getComponentType();
            if (MountedDrive.isStorage(type)) {
                Path root = dataRoot();
                VirtualFileSystem driveFs = root != null
                        ? DriveStorage.loadForOwner(stack, type, root, this, slot)
                        : DriveStorage.loadFromBlob(null, type);
                if (root == null) {
                    drivesPendingLoad = true;
                }
                installed = new MountedDrive(slot, type, driveFs);
                drivesBySlot.put(slot, installed);
            }
        }
        if (previous != null || installed != null) {
            applyMounts();
            pendingSync = true;
        }
        setChanged();
        handleHardwareRemovalWhilePowered();
    }

    @Override
    public boolean canPlaceItem(int slot, ItemStack stack) {
        return isValidForSlot(slot, stack);
    }

    @Override
    public boolean stillValid(Player player) {
        return Container.stillValidBlockEntity(this, player);
    }

    @Override
    public void clearContent() {
        for (Integer slot : drivesBySlot.keySet().toArray(new Integer[0])) {
            flushDrive(slot);
        }
        DriveStorage.releaseOwner(this);
        items.clear();
        if (!drivesBySlot.isEmpty()) {
            drivesBySlot.clear();
            applyMounts();
            pendingSync = true;
        }
        setChanged();
        handleHardwareRemovalWhilePowered();
    }
}
