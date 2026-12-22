package com.example.wasmtest.computer;

import com.example.wasmtest.ServerLimits;

import com.dylibso.chicory.runtime.ChicoryInterruptedException;
import com.dylibso.chicory.runtime.ExportFunction;
import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.ImportFunction;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Store;
import com.dylibso.chicory.runtime.WasmFunctionHandle;
import com.dylibso.chicory.wabt.Wat2Wasm;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.Export;
import com.dylibso.chicory.wasm.types.ExportSection;
import com.dylibso.chicory.wasm.types.ExternalType;
import com.dylibso.chicory.wasm.types.FunctionType;
import com.dylibso.chicory.wasm.types.MemoryLimits;
import com.dylibso.chicory.wasm.types.ValType;
import com.dylibso.chicory.wasi.WasiExitException;
import com.dylibso.chicory.wasi.WasiOptions;
import com.dylibso.chicory.wasi.WasiPreview1;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/**
 * Executes a single WebAssembly program on behalf of the computer.
 *
 * <p>Launch is by content: bytes starting with the {@code \0asm} magic run directly as a
 * binary module; anything else is treated as WAT text, compiled in memory with Chicory's
 * wabt parser, and run. The module may import the {@code env} host API:</p>
 * <ul>
 *     <li>{@code env.print(ptr, len)} — writes UTF-8 text to the terminal</li>
 *     <li>{@code env.argc() -> i32} / {@code env.argv(index, buf, bufLen) -> i32}</li>
 *     <li>legacy whole-file helpers {@code env.fs_read}, {@code env.fs_write},
 *         {@code env.fs_count}, {@code env.fs_list}</li>
 *     <li>descriptor I/O ({@link FdTable}): {@code env.fs_open(path, len, flags) -> fd}
 *         with {@code OPEN_READ/WRITE/CREATE/TRUNC/APPEND} flags, {@code env.fd_read},
 *         {@code env.fd_write}, {@code env.fd_seek(fd, offset, whence)},
 *         {@code env.fd_close}. The fd variants have distinct names because the legacy
 *         whole-file {@code fs_read}/{@code fs_write} imports use different signatures
 *         under the same names.</li>
 *     <li>{@code env.fs_stat(path, len, buf, cap) -> written} (text {@code size=N dir=0|1}),
 *         {@code env.fs_readdir} (newline separated names), {@code env.fs_mkdir},
 *         {@code env.fs_unlink}, {@code env.fs_rename(src, slen, dst, dlen)} — all
 *         returning {@code 0}/{@code -1} (or bytes written) style results</li>
 *     <li>{@code env.clock_ms() -> i64}, {@code env.sleep_ms(ms) -> 0/-1} (wakes up and
 *         fails as soon as the run is cancelled), {@code env.cwd_get(buf, cap)},
 *         {@code env.cwd_set(path, len) -> 0/-1}</li>
 *     <li>{@code env.sys_exec(pathPtr, pathLen, argvPtr, argc) -> status}: runs another
 *         program sequentially with the shared generation, fd table and memory limits;
 *         {@code argvPtr} points to an {@code argc} sized array of little-endian i32
 *         pointers to NUL-terminated strings (or {@code argc == 0} for just the path).
 *         Nesting is capped at {@link #MAX_EXEC_DEPTH}; status is {@code 0} on success,
 *         {@code -1} when the program is missing or the depth cap is hit, {@code -2} when
 *         the child program itself fails.</li>
 *     <li>{@code env.sys_compile_wat(srcPtr, srcLen, dstPtr, dstLen, errPtr, errCap) ->
 *         status}: compiles a WAT file to a binary module on a drive, atomically replacing
 *         the destination; {@code 0} ok, {@code -1} source missing, {@code -2} parse error
 *         (message written to the error buffer), {@code -3} destination/quota error.</li>
 *     <li>peripheral bus (see {@link PeripheralDevice}): {@code env.dev_count() -> n}
 *         (installed drives are registered as DISK devices, in slot order, plus any extra
 *         devices the host attached to this run), {@code env.dev_info(slot, out, cap) ->
 *         len} (text {@code type=N name=... abi=N status=N}), {@code env.dev_ioctl(slot,
 *         cmd, reqPtr, reqLen, respPtr, respCap) -> len}, {@code env.dev_poll(slot, out,
 *         cap) -> len} (non-blocking event read, {@code 0} = no event). Errors are the
 *         stable negative codes {@code ERR_NO_DEVICE=-1}, {@code ERR_UNSUPPORTED=-2},
 *         {@code ERR_BUFFER_TOO_SMALL=-3}, {@code ERR_INVALID_ARG=-4}.</li>
 * </ul>
 * WASI preview1 imports are available as well.
 *
 * <p>Host ABI is additive on top of this v1 set; the contract and the complete list of
 * {@code abi_version}, {@code clock_mono_ms}, {@code sys_power}, {@code ev_pull} and
 * {@code *_ex} imports live in {@code docs/HOST_ABI.md}.</p>
 *
 * <p>Every program runs with an explicit WASM memory page limit derived from installed
 * RAM and the server {@code maxRam} setting, and every host import is gated by a
 * {@link RunGuard} so cancelled runs cannot mutate shared state. All descriptors are
 * closed when the outermost run finishes or is cancelled.</p>
 */
public final class ComputerRuntime {
    /** Maximum single string a guest may print, to keep the terminal responsive. */
    private static final int MAX_PRINT_LENGTH = 8192;
    private static final long PAGE_SIZE = 65536L;
    private static final int MAX_WASM_PAGES = 65536;
    /** Bounded scratch size used when streaming fd reads/writes to guest memory. */
    private static final int IO_CHUNK_BYTES = 64 * 1024;
    /** Maximum nesting depth for {@code sys_exec} (top-level program is depth 0). */
    public static final int MAX_EXEC_DEPTH = 4;

    private ComputerRuntime() {
    }

    /**
     * Explicit memory budget for one program run. WASM pages are always 64 KiB.
     */
    public record ExecutionLimits(int maxMemoryPages) {
        public ExecutionLimits {
            if (maxMemoryPages < 1) {
                throw new IllegalArgumentException("maxMemoryPages must be at least 1");
            }
            if (maxMemoryPages > MAX_WASM_PAGES) {
                throw new IllegalArgumentException("maxMemoryPages must be at most " + MAX_WASM_PAGES);
            }
        }

        public static ExecutionLimits pages(int maxPages) {
            return new ExecutionLimits(maxPages);
        }

        /** Converts a byte budget into whole 64 KiB WASM pages (minimum one page). */
        public static ExecutionLimits bytes(long maxBytes) {
            long pages = Math.max(1L, maxBytes / PAGE_SIZE);
            return new ExecutionLimits((int) Math.min(MAX_WASM_PAGES, pages));
        }

        /** Default limit for direct callers/tests: the server default {@code maxRam}. */
        public static ExecutionLimits defaults() {
            return bytes(Math.min(ServerLimits.maxRamBytes(),
                    (long) MAX_WASM_PAGES * PAGE_SIZE));
        }
    }

    public record RunResult(boolean ok, boolean interrupted, boolean timedOut, String error) {
        public static RunResult success() {
            return new RunResult(true, false, false, null);
        }

        public static RunResult failure(String error) {
            return new RunResult(false, false, false, error);
        }

        public static RunResult wasInterrupted() {
            return new RunResult(false, true, false, "Execution interrupted");
        }

        public static RunResult wasInterrupted(boolean timedOut) {
            return new RunResult(false, true, timedOut,
                    timedOut ? "Execution timed out" : "Execution interrupted");
        }
    }

    /** State shared by a top-level program and every nested {@code sys_exec} child. */
    private static final class ExecutionContext {
        final ComputerFilesystem filesystem;
        final ExecutionLimits limits;
        final Consumer<String> sink;
        final FdTable fds;
        final List<PeripheralDevice> devices;
        final ExecutionSession session;
        final GpuScreenBuffer screen;

        ExecutionContext(ComputerFilesystem filesystem, ExecutionLimits limits,
                         Consumer<String> sink, List<PeripheralDevice> devices,
                         ExecutionSession session, GpuScreenBuffer screen) {
            this.filesystem = filesystem;
            this.limits = limits;
            this.sink = sink;
            this.fds = new FdTable(filesystem);
            this.devices = devices;
            this.session = session;
            this.screen = screen;
        }
    }

    public static RunResult execute(String name, byte[] code, List<String> args, ComputerFilesystem filesystem, Consumer<String> output) {
        return execute(name, code, args, filesystem, output, ExecutionLimits.defaults(), new RunGuard());
    }

    public static RunResult execute(String name, byte[] code, List<String> args, ComputerFilesystem filesystem,
                                    Consumer<String> output, ExecutionLimits limits, RunGuard guard) {
        return execute(name, code, args, filesystem, output, limits, guard, List.of());
    }

    /**
     * Runs a program with additional peripherals (for example a radio) attached after the
     * built-in DISK devices. Extra devices stay owned by the caller and are not closed.
     */
    public static RunResult execute(String name, byte[] code, List<String> args, ComputerFilesystem filesystem,
                                    Consumer<String> output, ExecutionLimits limits, RunGuard guard,
                                    List<PeripheralDevice> extraDevices) {
        return execute(name, code, args, filesystem, output, limits, guard, extraDevices, null);
    }

    /**
     * Full entry point with an optional long-lived {@link ExecutionSession}. When no session is
     * supplied a temporary one is created for this run and closed afterwards.
     */
    public static RunResult execute(String name, byte[] code, List<String> args, ComputerFilesystem filesystem,
                                    Consumer<String> output, ExecutionLimits limits, RunGuard guard,
                                    List<PeripheralDevice> extraDevices, ExecutionSession session) {
        return execute(name, code, args, filesystem, output, limits, guard, extraDevices, session, null);
    }

    /**
     * Full entry point with an optional long-lived {@link ExecutionSession} and an optional
     * shared {@link GpuScreenBuffer} that backs the {@code env.gpu_*} primitives.
     */
    public static RunResult execute(String name, byte[] code, List<String> args, ComputerFilesystem filesystem,
                                    Consumer<String> output, ExecutionLimits limits, RunGuard guard,
                                    List<PeripheralDevice> extraDevices, ExecutionSession session,
                                    GpuScreenBuffer screen) {
        final RunGuard runGuard = guard == null ? new RunGuard() : guard;
        final ExecutionLimits effectiveLimits = limits == null ? ExecutionLimits.defaults() : limits;
        final Consumer<String> sink = output == null ? text -> {
        } : output;
        final ExecutionSession actualSession;
        final boolean ownsSession;
        if (session == null) {
            actualSession = new ExecutionSession();
            ownsSession = true;
        } else {
            actualSession = session;
            ownsSession = false;
        }
        List<PeripheralDevice> devices = new ArrayList<>();
        if (filesystem != null) {
            for (MountedDrive drive : filesystem.drives()) {
                devices.add(new DiskDevice(drive));
            }
        }
        if (extraDevices != null) {
            devices.addAll(extraDevices);
        }
        final GpuScreenBuffer actualScreen = screen == null ? new GpuScreenBuffer() : screen;
        ExecutionContext context = new ExecutionContext(filesystem, effectiveLimits, sink,
                List.copyOf(devices), actualSession, actualScreen);
        try {
            return executeInternal(name, code, args, context, 0, runGuard);
        } finally {
            // Every descriptor is closed when the outermost run ends or is cancelled;
            // nested sys_exec children share this table and must not close it early.
            context.fds.closeAll();
            if (ownsSession) {
                actualSession.close();
            }
        }
    }

    private static RunResult executeInternal(String name, byte[] code, List<String> args,
                                             ExecutionContext context, int depth, RunGuard runGuard) {
        if (code == null || code.length == 0) {
            return RunResult.failure("empty program");
        }
        final RunGuard guard = runGuard;
        final ExecutionLimits effectiveLimits = context.limits;
        final ComputerFilesystem filesystem = context.filesystem;
        if (!guard.isActive()) {
            return RunResult.wasInterrupted(guard.cancelReason() == RunGuard.CancelReason.TIMED_OUT);
        }
        context.session.watchdog().register(guard, Thread.currentThread());
        context.session.registerProcess(guard, Thread.currentThread());
        try {
            WasmModule module;
            try {
                byte[] wasm;
                if (code.length >= 4 && code[0] == 0 && code[1] == 'a' && code[2] == 's' && code[3] == 'm') {
                    // Binary module: run by content, regardless of the file name/extension.
                    wasm = code;
                } else {
                    // WAT text (including "(module ...)"): compile in memory, then run.
                    wasm = Wat2Wasm.parse(new String(code, StandardCharsets.UTF_8));
                }
                module = Parser.parse(wasm);
            } catch (Throwable t) {
                return RunResult.failure("compile error: " + shortMessage(t));
            }
            if (!guard.isActive()) {
                return RunResult.wasInterrupted(guard.cancelReason() == RunGuard.CancelReason.TIMED_OUT);
            }

            MemoryLimits enforcedLimits = enforceMemoryLimits(module, effectiveLimits);
            if (enforcedLimits == null && !module.memorySection().isPresent()) {
                // Module has no linear memory: nothing to cap, execution is still bounded elsewhere.
            } else if (enforcedLimits == null) {
                return RunResult.failure("memory limit exceeded");
            }
            if (module.memorySection().isPresent() && module.memorySection().get().memoryCount() > 0) {
                int initial = module.memorySection().get().getMemory(0).limits().initialPages();
                if (initial > effectiveLimits.maxMemoryPages()) {
                    return RunResult.failure("memory limit exceeded: program requires " + initial
                            + " pages (" + (initial * PAGE_SIZE / 1024L) + " KiB), limit is "
                            + effectiveLimits.maxMemoryPages() + " pages");
                }
            }

            List<String> arguments = new ArrayList<>();
            if (args == null || args.isEmpty()) {
                arguments.add(name == null ? "program.wasm" : name);
            } else {
                arguments.addAll(args);
            }

            Consumer<String> guardedOutput = text -> guard.run(() -> context.sink.accept(text));
            SinkOutputStream stdout = new SinkOutputStream(guardedOutput);
            WasiOptions wasiOptions = WasiOptions.builder()
                    .withArguments(arguments)
                    .withStdout(stdout, false)
                    .withStderr(stdout, false)
                    .withThrowOnExit0(false)
                    .build();

            final MemoryLimits limitsToApply = enforcedLimits;
            final String instanceName = name == null ? "program" : name;
            try (WasiPreview1 wasi = WasiPreview1.builder().withOptions(wasiOptions).build()) {
                Store store = new Store();
                store.addFunction(wasi.toHostFunctions());
                store.addFunction(hostFunctions(context, guardedOutput, arguments, depth, guard));
                Instance instance = store.instantiate(instanceName, importValues -> {
                    Instance.Builder builder = Instance.builder(module).withImportValues(importValues);
                    if (limitsToApply != null) {
                        builder.withMemoryLimits(limitsToApply);
                    }
                    return builder.build();
                });

                guard.requireActive();
                String exportName = selectExport(instance, module);
                if (exportName == null) {
                    return RunResult.failure("no exported function _start, run or main found");
                }
                ExportFunction function = instance.export(exportName);
                function.apply();
                guard.requireActive();
                return RunResult.success();
            } catch (Throwable t) {
                if (t instanceof WasiExitException exit) {
                    return exit.exitCode() == 0
                            ? RunResult.success()
                            : RunResult.failure("program exited with code " + exit.exitCode());
                }
                if (t instanceof RunGuard.CancelledException || t instanceof ChicoryInterruptedException
                        || Thread.currentThread().isInterrupted() || hasInterruptCause(t)) {
                    // Clear the interrupt flag so pooled worker threads stay usable.
                    Thread.interrupted();
                    return RunResult.wasInterrupted(guard.cancelReason() == RunGuard.CancelReason.TIMED_OUT);
                }
                return RunResult.failure(shortMessage(t));
            }
        } finally {
            context.fds.closeOwnedBy(guard);
            context.session.watchdog().unregister(guard);
            context.session.unregisterProcess(guard);
        }
    }

    /**
     * Builds the Chicory memory limits for this module, capping both the declared initial
     * size and every future {@code memory.grow} call at {@code limits.maxMemoryPages()}.
     * Returns {@code null} when the module has no memory section or when its initial
     * memory already exceeds the budget.
     */
    private static MemoryLimits enforceMemoryLimits(WasmModule module, ExecutionLimits limits) {
        var memorySection = module.memorySection();
        if (memorySection.isEmpty() || memorySection.get().memoryCount() == 0) {
            return null;
        }
        MemoryLimits declared = memorySection.get().getMemory(0).limits();
        int initial = declared.initialPages();
        if (initial > limits.maxMemoryPages()) {
            return null;
        }
        int declaredMax = declared.maximumPages();
        int maxPages = limits.maxMemoryPages();
        if (declaredMax > 0) {
            maxPages = Math.min(maxPages, declaredMax);
        }
        if (maxPages < initial) {
            maxPages = initial;
        }
        return new MemoryLimits(initial, maxPages, declared.shared());
    }

    private static HostFunction host(String name, List<ValType> params, List<ValType> results,
                                     WasmFunctionHandle function) {
        return new HostFunction("env", name, params, results, function);
    }

    private static ImportFunction[] hostFunctions(ExecutionContext context, Consumer<String> output,
                                                  List<String> arguments, int depth, RunGuard guard) {
        ComputerFilesystem filesystem = context.filesystem;
        List<ValType> none = List.of();
        List<ValType> i32 = List.of(ValType.I32);
        List<ValType> i64 = List.of(ValType.I64);
        List<ValType> p1 = List.of(ValType.I32);
        List<ValType> p2 = List.of(ValType.I32, ValType.I32);
        List<ValType> p3 = List.of(ValType.I32, ValType.I32, ValType.I32);
        List<ValType> p4 = List.of(ValType.I32, ValType.I32, ValType.I32, ValType.I32);
        List<ValType> p5 = List.of(ValType.I32, ValType.I32, ValType.I32, ValType.I32, ValType.I32);
        List<ValType> p6 = List.of(ValType.I32, ValType.I32, ValType.I32, ValType.I32, ValType.I32, ValType.I32);

        HostFunction print = host("print", p2, none, (instance, args) -> {
            guard.requireActive();
            final int ptr = (int) args[0];
            int requested = (int) args[1];
            if (requested < 0) {
                return null;
            }
            final int len = Math.min(requested, MAX_PRINT_LENGTH);
            String text = guard.call(() -> readString(instance, ptr, len));
            if (!text.isEmpty()) {
                guard.run(() -> output.accept(text));
            }
            return null;
        });

        HostFunction argc = host("argc", none, i32, (instance, args) -> {
            guard.requireActive();
            return new long[]{arguments.size()};
        });

        HostFunction argv = host("argv", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int index = (int) args[0];
                if (index < 0 || index >= arguments.size()) {
                    return new long[]{-1};
                }
                byte[] bytes = arguments.get(index).getBytes(StandardCharsets.UTF_8);
                int written = writeString(instance, (int) args[1], (int) args[2], bytes);
                return new long[]{written};
            });
        });

        HostFunction fsRead = host("fs_read", p4, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                String fileName = readString(instance, (int) args[0], (int) args[1]);
                byte[] data = filesystem.readFileOrRom(fileName);
                if (data == null) {
                    return new long[]{-1};
                }
                int written = writeBytes(instance, (int) args[2], (int) args[3], data);
                return new long[]{written};
            });
        });

        HostFunction fsWrite = host("fs_write", p4, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                String fileName = readString(instance, (int) args[0], (int) args[1]);
                byte[] data = readBytes(instance, (int) args[2], (int) args[3]);
                String error = filesystem.writeFile(fileName, data);
                return new long[]{error == null ? 0 : -1};
            });
        });

        HostFunction fsCount = host("fs_count", none, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> new long[]{filesystem.listAllFiles().size()});
        });

        HostFunction fsList = host("fs_list", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int index = (int) args[0];
                List<String> files = filesystem.listAllFiles();
                if (index < 0 || index >= files.size()) {
                    return new long[]{-1};
                }
                byte[] bytes = files.get(index).getBytes(StandardCharsets.UTF_8);
                int written = writeString(instance, (int) args[1], (int) args[2], bytes);
                return new long[]{written};
            });
        });

        // ---- Descriptor based file I/O (see FdTable) ----

        HostFunction fsOpen = host("fs_open", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                String path = readString(instance, (int) args[0], (int) args[1]);
                FdTable.OpenResult result = context.fds.openResultLegacy(path, (int) args[2], guard);
                return new long[]{result.ok() ? result.fd() : -1};
            });
        });

        HostFunction fdRead = host("fd_read", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int fd = (int) args[0];
                int len = (int) args[2];
                if (len < 0) {
                    return new long[]{-1};
                }
                byte[] data = context.fds.read(fd, len);
                if (data == null) {
                    return new long[]{-1};
                }
                int written = writeBytes(instance, (int) args[1], len, data);
                return new long[]{written};
            });
        });

        HostFunction fdWrite = host("fd_write", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int fd = (int) args[0];
                byte[] data = readBytes(instance, (int) args[1], (int) args[2]);
                return new long[]{context.fds.write(fd, data)};
            });
        });

        HostFunction fsSeek = host("fs_seek", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                long position = context.fds.seek((int) args[0], (int) args[1], (int) args[2]);
                return new long[]{position < 0 || position > Integer.MAX_VALUE ? -1 : position};
            });
        });

        HostFunction fdClose = host("fd_close", i32, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> new long[]{context.fds.close((int) args[0]) ? 0 : -1});
        });

        HostFunction fsStat = host("fs_stat", p4, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                String path = readString(instance, (int) args[0], (int) args[1]);
                if (!filesystem.exists(path)) {
                    return new long[]{-1};
                }
                String text = "size=" + filesystem.size(path)
                        + " dir=" + (filesystem.isDirectory(path) ? 1 : 0) + "\n";
                int written = writeString(instance, (int) args[2], (int) args[3],
                        text.getBytes(StandardCharsets.UTF_8));
                return new long[]{written};
            });
        });

        HostFunction fsReaddir = host("fs_readdir", p4, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                String path = readString(instance, (int) args[0], (int) args[1]);
                List<VirtualFileSystem.Entry> entries = filesystem.list(path);
                if (entries == null) {
                    return new long[]{-1};
                }
                StringBuilder text = new StringBuilder();
                for (VirtualFileSystem.Entry entry : entries) {
                    text.append(entry.name()).append('\n');
                }
                int written = writeString(instance, (int) args[2], (int) args[3],
                        text.toString().getBytes(StandardCharsets.UTF_8));
                return new long[]{written};
            });
        });

        HostFunction fsMkdir = host("fs_mkdir", p2, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                String path = readString(instance, (int) args[0], (int) args[1]);
                return new long[]{filesystem.mkdir(path, false) == null ? 0 : -1};
            });
        });

        HostFunction fsUnlink = host("fs_unlink", p2, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                String path = readString(instance, (int) args[0], (int) args[1]);
                // Files unlink directly; directories only when empty (rmdir semantics,
                // which is what recursive guest `rm -r` implementations need).
                return new long[]{filesystem.delete(path, false) == null ? 0 : -1};
            });
        });

        HostFunction fsRename = host("fs_rename", p4, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                String source = readString(instance, (int) args[0], (int) args[1]);
                String destination = readString(instance, (int) args[2], (int) args[3]);
                return new long[]{filesystem.move(source, destination) == null ? 0 : -1};
            });
        });

        // ---- Clock, sleep and working directory ----

        HostFunction clockMs = host("clock_ms", none, i64, (instance, args) -> {
            guard.requireActive();
            return new long[]{System.currentTimeMillis()};
        });

        HostFunction sleepMs = host("sleep_ms", p1, i32, (instance, args) -> {
            // Deliberately outside guard.call: holding the guard monitor here would block
            // the server thread's cancel() for the whole sleep. Instead, poll the guard
            // between short sleeps so cancellation wakes the guest promptly.
            guard.requireActive();
            long remaining = args[0];
            if (remaining < 0) {
                return new long[]{-1};
            }
            boolean blocking = remaining > 0;
            if (blocking) {
                context.session.watchdog().pause(guard);
            }
            try {
                while (remaining > 0) {
                    long chunk = Math.min(10L, remaining);
                    try {
                        Thread.sleep(chunk);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        guard.requireActive();
                        throw new IllegalStateException("sleep interrupted", e);
                    }
                    remaining -= chunk;
                    guard.requireActive();
                }
            } finally {
                if (blocking) {
                    context.session.watchdog().resume(guard);
                }
            }
            return new long[]{0};
        });

        HostFunction cwdGet = host("cwd_get", p2, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int written = writeString(instance, (int) args[0], (int) args[1],
                        filesystem.cwd().getBytes(StandardCharsets.UTF_8));
                return new long[]{written};
            });
        });

        HostFunction cwdSet = host("cwd_set", p2, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                String path = readString(instance, (int) args[0], (int) args[1]);
                if (path.isEmpty()) {
                    return new long[]{-1};
                }
                // changeCwd resolves relative to the current directory and normalises
                // "." / ".." segments, clamped at "/" so a guest cannot escape above root.
                return new long[]{filesystem.changeCwd(path) == null ? 0 : -1};
            });
        });

        // ---- sys_exec / sys_compile_wat ----

        HostFunction sysExec = host("sys_exec", p4, i32, (instance, args) -> {
            guard.requireActive();
            if (depth >= MAX_EXEC_DEPTH) {
                return new long[]{-1};
            }
            String path = guard.call(() -> readString(instance, (int) args[0], (int) args[1]));
            if (path.isEmpty()) {
                return new long[]{-1};
            }
            int argCount = (int) args[3];
            if (argCount < 0) {
                return new long[]{-1};
            }
            List<String> childArgs = new ArrayList<>();
            if (argCount > 0) {
                final int argvPtr = (int) args[2];
                List<String> parsed = guard.call(() -> {
                    List<String> list = new ArrayList<>();
                    for (int i = 0; i < argCount; i++) {
                        long strPtr = readI32(instance, argvPtr + i * 4);
                        list.add(strPtr == 0 ? "" : readCString(instance, (int) strPtr));
                    }
                    return list;
                });
                childArgs.addAll(parsed);
            }
            if (childArgs.isEmpty()) {
                childArgs.add(path);
            }
            byte[] childCode = guard.call(() -> filesystem.readFileOrRom(path));
            if (childCode == null) {
                return new long[]{-1};
            }
            // Run the child sequentially without holding the guard monitor, so cancelling
            // this run from the server thread stays responsive. The child gets its own
            // RunGuard so Ctrl+C can interrupt just the child.
            RunResult child = executeChild(path, childCode, childArgs, context, depth, guard);
            if (child.interrupted()) {
                guard.requireActive();
                return new long[]{-1};
            }
            return new long[]{child.ok() ? 0 : -2};
        });

        HostFunction sysCompileWat = host("sys_compile_wat", p6, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                String source = readString(instance, (int) args[0], (int) args[1]);
                String destination = readString(instance, (int) args[2], (int) args[3]);
                int errPtr = (int) args[4];
                int errCap = (int) args[5];
                byte[] sourceBytes = filesystem.readFileOrRom(source);
                if (sourceBytes == null) {
                    writeString(instance, errPtr, errCap,
                            ("not found: " + source).getBytes(StandardCharsets.UTF_8));
                    return new long[]{-1};
                }
                byte[] wasm;
                try {
                    wasm = Wat2Wasm.parse(new String(sourceBytes, StandardCharsets.UTF_8));
                } catch (Throwable t) {
                    writeString(instance, errPtr, errCap,
                            shortMessage(t).getBytes(StandardCharsets.UTF_8));
                    return new long[]{-2};
                }
                if (wasm.length > VirtualFileSystem.MAX_FILE_SIZE) {
                    writeString(instance, errPtr, errCap,
                            ("compiled module too large (max " + VirtualFileSystem.MAX_FILE_SIZE + " bytes)")
                                    .getBytes(StandardCharsets.UTF_8));
                    return new long[]{-3};
                }
                // Single whole-file replace under the filesystem lock: atomic for readers,
                // and quota/MAX_FILE_SIZE are enforced by VirtualFileSystem.writeFile.
                String error = filesystem.writeFile(destination, wasm);
                if (error != null) {
                    writeString(instance, errPtr, errCap, error.getBytes(StandardCharsets.UTF_8));
                    return new long[]{-3};
                }
                return new long[]{0};
            });
        });

        // ---- Peripheral bus (dev_count / dev_info / dev_ioctl / dev_poll) ----

        HostFunction devCount = host("dev_count", none, i32, (instance, args) -> {
            guard.requireActive();
            return new long[]{context.devices.size()};
        });

        HostFunction devInfo = host("dev_info", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int slot = (int) args[0];
                int cap = (int) args[2];
                if (cap < 0) {
                    return new long[]{PeripheralDevice.ERR_INVALID_ARG};
                }
                PeripheralDevice device = slot >= 0 && slot < context.devices.size()
                        ? context.devices.get(slot) : null;
                if (device == null) {
                    return new long[]{PeripheralDevice.ERR_NO_DEVICE};
                }
                String text = "type=" + device.typeId() + " name=" + device.name()
                        + " abi=" + device.abiVersion() + " status=" + device.status() + "\n";
                byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
                if (bytes.length > cap) {
                    return new long[]{PeripheralDevice.ERR_BUFFER_TOO_SMALL};
                }
                int written = writeBytes(instance, (int) args[1], cap, bytes);
                return new long[]{written};
            });
        });

        HostFunction devIoctl = host("dev_ioctl", p6, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int slot = (int) args[0];
                int cmd = (int) args[1];
                int respCap = (int) args[5];
                if (respCap < 0 || respCap > EditorLimits.MAX_BYTES) {
                    return new long[]{PeripheralDevice.ERR_INVALID_ARG};
                }
                PeripheralDevice device = slot >= 0 && slot < context.devices.size()
                        ? context.devices.get(slot) : null;
                if (device == null) {
                    return new long[]{PeripheralDevice.ERR_NO_DEVICE};
                }
                byte[] request = readBytes(instance, (int) args[2], (int) args[3]);
                byte[] response = new byte[respCap];
                int len = device.ioctl(cmd, request, response);
                if (len < 0) {
                    return new long[]{len};
                }
                if (len > respCap) {
                    return new long[]{PeripheralDevice.ERR_BUFFER_TOO_SMALL};
                }
                int written = writeBytes(instance, (int) args[4], respCap,
                        Arrays.copyOf(response, len));
                return new long[]{written};
            });
        });

        HostFunction devPoll = host("dev_poll", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int slot = (int) args[0];
                int cap = (int) args[2];
                if (cap < 0 || cap > EditorLimits.MAX_BYTES) {
                    return new long[]{PeripheralDevice.ERR_INVALID_ARG};
                }
                PeripheralDevice device = slot >= 0 && slot < context.devices.size()
                        ? context.devices.get(slot) : null;
                if (device == null) {
                    return new long[]{PeripheralDevice.ERR_NO_DEVICE};
                }
                byte[] buffer = new byte[cap];
                int len = device.poll(buffer);
                if (len < 0) {
                    return new long[]{len};
                }
                if (len > cap) {
                    return new long[]{PeripheralDevice.ERR_BUFFER_TOO_SMALL};
                }
                int written = writeBytes(instance, (int) args[1], cap, Arrays.copyOf(buffer, len));
                return new long[]{written};
            });
        });

        // ---- Host ABI host imports (additive; every v1 import above stays untouched) ----

        HostFunction abiVersion = host("abi_version", none, i32, (instance, args) -> {
            guard.requireActive();
            return new long[]{HostAbi.ABI_VERSION};
        });

        HostFunction clockMonoMs = host("clock_mono_ms", none, i64, (instance, args) -> {
            guard.requireActive();
            return new long[]{context.session.clockMonoMs()};
        });

        HostFunction sysPower = host("sys_power", p1, i32, (instance, args) -> {
            guard.requireActive();
            return new long[]{context.session.requestPower((int) args[0])};
        });

        HostFunction evPull = host("ev_pull", p3, i32, (instance, args) -> {
            guard.requireActive();
            int timeoutMs = (int) args[0];
            int outPtr = (int) args[1];
            int outCap = (int) args[2];
            if (outCap < HostAbi.EVENT_HEADER_SIZE) {
                return new long[]{HostAbi.EINVAL};
            }
            if (!rangeValid(instance, outPtr, outCap)) {
                return new long[]{HostAbi.EFAULT};
            }
            boolean blocking = timeoutMs != 0;
            if (blocking) {
                context.session.watchdog().pause(guard);
            }
            try {
                EventQueue.Pull pull = context.session.events().pull(
                        timeoutMs, outCap, guard, context.session::consumeInterrupt);
                if (pull.status() == EventQueue.PULL_EVENT) {
                    instance.memory().write(outPtr, pull.data());
                    return new long[]{pull.data().length};
                }
                if (pull.status() == EventQueue.PULL_TIMEOUT) {
                    return new long[]{0};
                }
                return new long[]{pull.status() < 0 ? pull.status() : HostAbi.ERANGE};
            } finally {
                if (blocking) {
                    context.session.watchdog().resume(guard);
                }
            }
        });

        HostFunction argvEx = host("argv_ex", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int index = (int) args[0];
                int outPtr = (int) args[1];
                int outCap = (int) args[2];
                if (index < 0 || index >= arguments.size()) {
                    return new long[]{HostAbi.EINVAL};
                }
                if (outCap < 0) {
                    return new long[]{HostAbi.EINVAL};
                }
                if (!rangeValid(instance, outPtr, outCap)) {
                    return new long[]{HostAbi.EFAULT};
                }
                byte[] bytes = arguments.get(index).getBytes(StandardCharsets.UTF_8);
                if (bytes.length > outCap) {
                    return new long[]{HostAbi.ERANGE};
                }
                if (bytes.length > 0) {
                    instance.memory().write(outPtr, bytes);
                }
                return new long[]{bytes.length};
            });
        });

        HostFunction fsOpenEx = host("fs_open_ex", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                GuestString path = readPathString(instance, (int) args[0], (int) args[1]);
                if (path.error() != 0) {
                    return new long[]{path.error()};
                }
                FdTable.OpenResult result = context.fds.openResultEx(path.value(), (int) args[2], guard);
                return new long[]{result.ok() ? result.fd() : result.error().code()};
            });
        });

        HostFunction fdReadEx = host("fd_read_ex", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int fd = (int) args[0];
                int outPtr = (int) args[1];
                int len = (int) args[2];
                if (len < 0) {
                    return new long[]{HostAbi.EINVAL};
                }
                if (!rangeValid(instance, outPtr, len)) {
                    return new long[]{HostAbi.EFAULT};
                }
                if (len > HostAbi.MAX_IO_CHUNK_BYTES) {
                    return new long[]{HostAbi.EINVAL};
                }
                if (len == 0) {
                    FdTable.ReadIntoResult result = context.fds.readInto(fd, new byte[0], 0, 0);
                    return new long[]{result.ok() ? 0 : result.error().code()};
                }
                byte[] buffer = new byte[Math.min(len, IO_CHUNK_BYTES)];
                int total = 0;
                while (total < len) {
                    int want = Math.min(buffer.length, len - total);
                    FdTable.ReadIntoResult result = context.fds.readInto(fd, buffer, 0, want);
                    if (!result.ok()) {
                        return new long[]{result.error().code()};
                    }
                    if (result.length() == 0) {
                        break;
                    }
                    instance.memory().write(outPtr + total, buffer, 0, result.length());
                    total += result.length();
                    if (result.length() < want) {
                        break;
                    }
                }
                return new long[]{total};
            });
        });

        HostFunction fdWriteEx = host("fd_write_ex", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int fd = (int) args[0];
                int dataPtr = (int) args[1];
                int len = (int) args[2];
                if (len < 0) {
                    return new long[]{HostAbi.EINVAL};
                }
                if (!rangeValid(instance, dataPtr, len)) {
                    return new long[]{HostAbi.EFAULT};
                }
                if (len > HostAbi.MAX_IO_CHUNK_BYTES) {
                    return new long[]{HostAbi.EINVAL};
                }
                if (len == 0) {
                    FdTable.WriteResult result = context.fds.writeResult(fd, new byte[0]);
                    return new long[]{result.ok() ? 0 : result.error().code()};
                }
                int total = 0;
                while (total < len) {
                    int want = Math.min(IO_CHUNK_BYTES, len - total);
                    byte[] payload = instance.memory().readBytes(dataPtr + total, want);
                    FdTable.WriteResult result = context.fds.writeResult(fd, payload);
                    if (!result.ok()) {
                        return new long[]{result.error().code()};
                    }
                    total += result.written();
                    if (result.written() < want) {
                        break;
                    }
                }
                return new long[]{total};
            });
        });

        HostFunction fsSeekEx = host("fs_seek_ex", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                FdTable.SeekResult result =
                        context.fds.seekResult((int) args[0], (int) args[1], (int) args[2]);
                if (!result.ok()) {
                    return new long[]{result.error().code()};
                }
                if (result.position() > Integer.MAX_VALUE) {
                    return new long[]{HostAbi.EFBIG};
                }
                return new long[]{(int) result.position()};
            });
        });

        HostFunction fdCloseEx = host("fd_close_ex", p1, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                FsError error = context.fds.closeResult((int) args[0]);
                return new long[]{error == null ? 0 : error.code()};
            });
        });

        HostFunction fsStatEx = host("fs_stat_ex", p4, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                GuestString path = readPathString(instance, (int) args[0], (int) args[1]);
                if (path.error() != 0) {
                    return new long[]{path.error()};
                }
                int outPtr = (int) args[2];
                int outCap = (int) args[3];
                if (outCap < HostAbi.STAT_SIZE) {
                    return new long[]{HostAbi.ERANGE};
                }
                if (!rangeValid(instance, outPtr, HostAbi.STAT_SIZE)) {
                    return new long[]{HostAbi.EFAULT};
                }
                if (!filesystem.exists(path.value())) {
                    return new long[]{HostAbi.ENOENT};
                }
                boolean directory = filesystem.isDirectory(path.value());
                int size = directory ? 0 : filesystem.size(path.value());
                boolean writable = filesystem.isWritable(path.value());
                int flags = (directory ? HostAbi.STAT_FLAG_IS_DIR : 0)
                        | (writable ? HostAbi.STAT_FLAG_WRITABLE : 0);
                byte[] encoded = ByteBuffer.allocate(HostAbi.STAT_SIZE)
                        .order(ByteOrder.LITTLE_ENDIAN)
                        .putLong(size)
                        .putInt(flags)
                        .putInt(0)
                        .array();
                instance.memory().write(outPtr, encoded);
                return new long[]{0};
            });
        });

        HostFunction fsReaddirEx = host("fs_readdir_ex", p4, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                GuestString path = readPathString(instance, (int) args[0], (int) args[1]);
                if (path.error() != 0) {
                    return new long[]{path.error()};
                }
                int outPtr = (int) args[2];
                int outCap = (int) args[3];
                if (outCap < 0) {
                    return new long[]{HostAbi.EINVAL};
                }
                if (!rangeValid(instance, outPtr, outCap)) {
                    return new long[]{HostAbi.EFAULT};
                }
                if (!filesystem.exists(path.value())) {
                    return new long[]{HostAbi.ENOENT};
                }
                if (!filesystem.isDirectory(path.value())) {
                    return new long[]{HostAbi.ENOTDIR};
                }
                List<VirtualFileSystem.Entry> entries = filesystem.list(path.value());
                if (entries == null) {
                    return new long[]{HostAbi.ENOENT};
                }
                StringBuilder text = new StringBuilder();
                for (VirtualFileSystem.Entry entry : entries) {
                    text.append(entry.name());
                    if (entry.directory()) {
                        text.append('/');
                    }
                    text.append('\n');
                }
                byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
                if (bytes.length > outCap) {
                    return new long[]{HostAbi.ERANGE};
                }
                if (bytes.length > 0) {
                    instance.memory().write(outPtr, bytes);
                }
                return new long[]{bytes.length};
            });
        });

        HostFunction fsMkdirEx = host("fs_mkdir_ex", p2, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                GuestString path = readPathString(instance, (int) args[0], (int) args[1]);
                if (path.error() != 0) {
                    return new long[]{path.error()};
                }
                FsError error = filesystem.mkdirResult(path.value(), false);
                return new long[]{error == null ? 0 : error.code()};
            });
        });

        HostFunction fsUnlinkEx = host("fs_unlink_ex", p2, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                GuestString path = readPathString(instance, (int) args[0], (int) args[1]);
                if (path.error() != 0) {
                    return new long[]{path.error()};
                }
                FsError error = filesystem.deleteResult(path.value(), false);
                return new long[]{error == null ? 0 : error.code()};
            });
        });

        HostFunction fsRenameEx = host("fs_rename_ex", p4, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                GuestString source = readPathString(instance, (int) args[0], (int) args[1]);
                if (source.error() != 0) {
                    return new long[]{source.error()};
                }
                GuestString destination = readPathString(instance, (int) args[2], (int) args[3]);
                if (destination.error() != 0) {
                    return new long[]{destination.error()};
                }
                FsError error = filesystem.moveResult(source.value(), destination.value());
                return new long[]{error == null ? 0 : error.code()};
            });
        });

        HostFunction cwdGetEx = host("cwd_get_ex", p2, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int outPtr = (int) args[0];
                int outCap = (int) args[1];
                if (outCap < 0) {
                    return new long[]{HostAbi.EINVAL};
                }
                if (!rangeValid(instance, outPtr, outCap)) {
                    return new long[]{HostAbi.EFAULT};
                }
                byte[] bytes = filesystem.cwd().getBytes(StandardCharsets.UTF_8);
                if (bytes.length > outCap) {
                    return new long[]{HostAbi.ERANGE};
                }
                if (bytes.length > 0) {
                    instance.memory().write(outPtr, bytes);
                }
                return new long[]{bytes.length};
            });
        });

        HostFunction cwdSetEx = host("cwd_set_ex", p2, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                GuestString path = readPathString(instance, (int) args[0], (int) args[1]);
                if (path.error() != 0) {
                    return new long[]{path.error()};
                }
                FsError error = filesystem.changeCwdResult(path.value());
                return new long[]{error == null ? 0 : error.code()};
            });
        });

        HostFunction sysExecEx = host("sys_exec_ex", p4, i32, (instance, args) -> {
            guard.requireActive();
            if (depth >= MAX_EXEC_DEPTH) {
                return new long[]{HostAbi.E2BIG};
            }
            GuestString path = guard.call(() -> readPathString(instance, (int) args[0], (int) args[1]));
            if (path.error() != 0) {
                return new long[]{path.error()};
            }
            int argvPtr = (int) args[2];
            int argCount = (int) args[3];
            if (argCount < 0) {
                return new long[]{HostAbi.EINVAL};
            }
            if (argCount > HostAbi.MAX_ARGC) {
                return new long[]{HostAbi.E2BIG};
            }
            List<String> childArgs = new ArrayList<>();
            if (argCount > 0) {
                GuestArgList parsed = guard.call(() -> readArgv(instance, argvPtr, argCount));
                if (parsed.error() != 0) {
                    return new long[]{parsed.error()};
                }
                childArgs.addAll(parsed.args());
            }
            if (childArgs.isEmpty()) {
                childArgs.add(path.value());
            }
            byte[] childCode = guard.call(() -> filesystem.readFileOrRom(path.value()));
            if (childCode == null) {
                return new long[]{HostAbi.ENOENT};
            }
            RunResult child = executeChild(path.value(), childCode, childArgs, context, depth, guard);
            if (!guard.isActive()) {
                guard.requireActive();
            }
            if (child.interrupted()) {
                return new long[]{child.timedOut() ? HostAbi.ETIMEDOUT : HostAbi.EINTR};
            }
            return new long[]{child.ok() ? 0 : HostAbi.EIO};
        });

        HostFunction sysCompileWatEx = host("sys_compile_wat_ex", p6, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                GuestString source = readPathString(instance, (int) args[0], (int) args[1]);
                if (source.error() != 0) {
                    return new long[]{source.error()};
                }
                GuestString destination = readPathString(instance, (int) args[2], (int) args[3]);
                if (destination.error() != 0) {
                    return new long[]{destination.error()};
                }
                int errPtr = (int) args[4];
                int errCap = (int) args[5];
                if (errCap < 0) {
                    return new long[]{HostAbi.EINVAL};
                }
                if (errCap > 0 && !rangeValid(instance, errPtr, errCap)) {
                    return new long[]{HostAbi.EFAULT};
                }
                byte[] sourceBytes = filesystem.readFileOrRom(source.value());
                if (sourceBytes == null) {
                    writeErrorText(instance, errPtr, errCap, "not found: " + source.value());
                    return new long[]{HostAbi.ENOENT};
                }
                if (sourceBytes.length > VirtualFileSystem.MAX_FILE_SIZE) {
                    writeErrorText(instance, errPtr, errCap,
                            "source too large (max " + VirtualFileSystem.MAX_FILE_SIZE + " bytes)");
                    return new long[]{HostAbi.EFBIG};
                }
                byte[] wasm;
                try {
                    wasm = Wat2Wasm.parse(new String(sourceBytes, StandardCharsets.UTF_8));
                } catch (Throwable t) {
                    writeErrorText(instance, errPtr, errCap, shortMessage(t));
                    return new long[]{HostAbi.EINVAL};
                }
                if (wasm.length > VirtualFileSystem.MAX_FILE_SIZE) {
                    writeErrorText(instance, errPtr, errCap,
                            "compiled module too large (max " + VirtualFileSystem.MAX_FILE_SIZE + " bytes)");
                    return new long[]{HostAbi.EFBIG};
                }
                FsError error = filesystem.writeFileResult(destination.value(), wasm);
                if (error != null) {
                    writeErrorText(instance, errPtr, errCap, error.message());
                    return new long[]{error.code()};
                }
                return new long[]{0};
            });
        });

        HostFunction devInfoEx = host("dev_info_ex", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int slot = (int) args[0];
                int outPtr = (int) args[1];
                int outCap = (int) args[2];
                if (outCap < HostAbi.DEV_INFO_SIZE) {
                    return new long[]{HostAbi.ERANGE};
                }
                if (!rangeValid(instance, outPtr, HostAbi.DEV_INFO_SIZE)) {
                    return new long[]{HostAbi.EFAULT};
                }
                PeripheralDevice device = slot >= 0 && slot < context.devices.size()
                        ? context.devices.get(slot) : null;
                if (device == null) {
                    return new long[]{HostAbi.ENODEV};
                }
                String name = device.name() == null ? "" : device.name();
                byte[] nameBytes = EditorLimits.truncateUtf8(name, HostAbi.DEV_INFO_NAME_MAX)
                        .getBytes(StandardCharsets.UTF_8);
                ByteBuffer buffer = ByteBuffer.allocate(HostAbi.DEV_INFO_SIZE)
                        .order(ByteOrder.LITTLE_ENDIAN);
                buffer.putInt(device.typeId());
                buffer.putInt(device.abiVersion());
                buffer.putInt(device.status());
                buffer.putInt(nameBytes.length);
                buffer.put(nameBytes);
                instance.memory().write(outPtr, buffer.array());
                return new long[]{0};
            });
        });

        HostFunction devIoctlEx = host("dev_ioctl_ex", p6, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int slot = (int) args[0];
                int cmd = (int) args[1];
                int reqPtr = (int) args[2];
                int reqLen = (int) args[3];
                int respPtr = (int) args[4];
                int respCap = (int) args[5];
                if (reqLen < 0 || respCap < 0 || respCap > EditorLimits.MAX_BYTES) {
                    return new long[]{HostAbi.EINVAL};
                }
                if (!rangeValid(instance, reqPtr, reqLen)
                        || !rangeValid(instance, respPtr, respCap)) {
                    return new long[]{HostAbi.EFAULT};
                }
                PeripheralDevice device = slot >= 0 && slot < context.devices.size()
                        ? context.devices.get(slot) : null;
                if (device == null) {
                    return new long[]{HostAbi.ENODEV};
                }
                byte[] request = reqLen == 0 ? new byte[0] : instance.memory().readBytes(reqPtr, reqLen);
                byte[] response = new byte[respCap];
                int len = device.ioctl(cmd, request, response);
                if (len < 0) {
                    return new long[]{mapDeviceError(len)};
                }
                if (len > respCap) {
                    return new long[]{HostAbi.ERANGE};
                }
                if (len > 0) {
                    instance.memory().write(respPtr, Arrays.copyOf(response, len));
                }
                return new long[]{len};
            });
        });

        HostFunction devPollEx = host("dev_poll_ex", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int slot = (int) args[0];
                int outPtr = (int) args[1];
                int outCap = (int) args[2];
                if (outCap < 0 || outCap > EditorLimits.MAX_BYTES) {
                    return new long[]{HostAbi.EINVAL};
                }
                if (!rangeValid(instance, outPtr, outCap)) {
                    return new long[]{HostAbi.EFAULT};
                }
                PeripheralDevice device = slot >= 0 && slot < context.devices.size()
                        ? context.devices.get(slot) : null;
                if (device == null) {
                    return new long[]{HostAbi.ENODEV};
                }
                byte[] buffer = new byte[outCap];
                int len = device.poll(buffer);
                if (len < 0) {
                    return new long[]{mapDeviceError(len)};
                }
                if (len > outCap) {
                    return new long[]{HostAbi.ERANGE};
                }
                if (len > 0) {
                    instance.memory().write(outPtr, Arrays.copyOf(buffer, len));
                }
                return new long[]{len};
            });
        });

        // ---- GPU cell-screen primitives ----

        HostFunction gpuSize = host("gpu_size", none, i32, (instance, args) -> {
            guard.requireActive();
            return new long[]{context.screen.packedSize()};
        });

        HostFunction gpuSetFg = host("gpu_set_fg", p1, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                context.screen.setForeground((int) args[0]);
                context.screen.markProgramOwned();
                return new long[]{0};
            });
        });

        HostFunction gpuSetBg = host("gpu_set_bg", p1, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                context.screen.setBackground((int) args[0]);
                context.screen.markProgramOwned();
                return new long[]{0};
            });
        });

        HostFunction gpuSetText = host("gpu_set_text", p4, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int x = (int) args[0];
                int y = (int) args[1];
                int ptr = (int) args[2];
                int len = (int) args[3];
                if (len < 0) {
                    return new long[]{HostAbi.EINVAL};
                }
                if (!rangeValid(instance, ptr, len)) {
                    return new long[]{HostAbi.EFAULT};
                }
                if (len > GpuScreenBuffer.MAX_TEXT_BYTES) {
                    return new long[]{HostAbi.EINVAL};
                }
                String text;
                try {
                    text = EditorLimits.decodeStrictUtf8(
                            len == 0 ? new byte[0] : instance.memory().readBytes(ptr, len));
                } catch (CharacterCodingException e) {
                    return new long[]{HostAbi.EINVAL};
                }
                int written = context.screen.setText(x, y, text);
                if (written >= 0) {
                    context.screen.markProgramOwned();
                }
                return new long[]{written};
            });
        });

        HostFunction gpuFill = host("gpu_fill", p5, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int status = context.screen.fill((int) args[0], (int) args[1],
                        (int) args[2], (int) args[3], (int) args[4]);
                if (status == 0) {
                    context.screen.markProgramOwned();
                }
                return new long[]{status};
            });
        });

        HostFunction gpuCopy = host("gpu_copy", p6, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int status = context.screen.copy((int) args[0], (int) args[1],
                        (int) args[2], (int) args[3], (int) args[4], (int) args[5]);
                if (status == 0) {
                    context.screen.markProgramOwned();
                }
                return new long[]{status};
            });
        });

        HostFunction gpuSetCursor = host("gpu_set_cursor", p3, i32, (instance, args) -> {
            guard.requireActive();
            return guard.call(() -> {
                int status = context.screen.setCursor((int) args[0], (int) args[1],
                        ((int) args[2]) != 0);
                if (status == 0) {
                    context.screen.markProgramOwned();
                }
                return new long[]{status};
            });
        });

        return new ImportFunction[]{print, argc, argv, fsRead, fsWrite, fsCount, fsList,
                fsOpen, fdRead, fdWrite, fsSeek, fdClose, fsStat, fsReaddir, fsMkdir, fsUnlink,
                fsRename, clockMs, sleepMs, cwdGet, cwdSet, sysExec, sysCompileWat,
                devCount, devInfo, devIoctl, devPoll,
                abiVersion, clockMonoMs, sysPower, evPull, argvEx, fsOpenEx, fdReadEx, fdWriteEx,
                fsSeekEx, fdCloseEx, fsStatEx, fsReaddirEx, fsMkdirEx, fsUnlinkEx, fsRenameEx,
                cwdGetEx, cwdSetEx, sysExecEx, sysCompileWatEx, devInfoEx, devIoctlEx, devPollEx,
                gpuSize, gpuSetFg, gpuSetBg, gpuSetText, gpuFill, gpuCopy, gpuSetCursor};
    }

    private record GuestString(String value, int error) {
    }

    private record GuestArgList(List<String> args, int error) {
    }

    /**
     * Runs a nested {@code sys_exec} child with its own {@link RunGuard}. The parent's spin
     * budget is paused/reset while it waits, and the child is registered in the session so
     * Ctrl+C can interrupt just the child.
     */
    private static RunResult executeChild(String name, byte[] code, List<String> args,
                                           ExecutionContext context, int depth, RunGuard parentGuard) {
        RunGuard childGuard = parentGuard.newChild();
        context.session.watchdog().pause(parentGuard);
        parentGuard.setActiveChild(childGuard);
        try {
            return executeInternal(name, code, args, context, depth + 1, childGuard);
        } finally {
            parentGuard.clearActiveChild(childGuard);
            // Waiting for a child must not drain the parent's spin budget: otherwise a
            // parent could burn 4.9 s, spawn a child, and get a fresh 5 s budget back.
            context.session.watchdog().resumeKeepingBudget(parentGuard);
        }
    }

    private static int mapDeviceError(int code) {
        if (HostAbi.isHostErrno(code)) {
            // The -100..-199 block is reserved for host errno values; a device returning
            // something in that range is a protocol violation, so do not let it spoof ENOENT etc.
            return HostAbi.EIO;
        }
        return switch (code) {
            case PeripheralDevice.ERR_NO_DEVICE -> HostAbi.ENODEV;
            case PeripheralDevice.ERR_UNSUPPORTED -> HostAbi.ENOSYS;
            case PeripheralDevice.ERR_BUFFER_TOO_SMALL -> HostAbi.ERANGE;
            case PeripheralDevice.ERR_INVALID_ARG -> HostAbi.EINVAL;
            default -> code;
        };
    }

    private static boolean rangeValid(Instance instance, int ptr, int len) {
        if (ptr < 0 || len < 0) {
            return false;
        }
        return (long) ptr + (long) len <= memorySize(instance);
    }

    private static GuestString readPathString(Instance instance, int ptr, int len) {
        if (len <= 0) {
            return new GuestString(null, HostAbi.EINVAL);
        }
        if (!rangeValid(instance, ptr, len)) {
            return new GuestString(null, HostAbi.EFAULT);
        }
        if (len > HostAbi.MAX_PATH_BYTES) {
            return new GuestString(null, HostAbi.ENAMETOOLONG);
        }
        try {
            String text = EditorLimits.decodeStrictUtf8(instance.memory().readBytes(ptr, len));
            if (text.indexOf('\0') >= 0) {
                return new GuestString(null, HostAbi.EINVAL);
            }
            return new GuestString(text, 0);
        } catch (CharacterCodingException e) {
            return new GuestString(null, HostAbi.EINVAL);
        }
    }

    private static GuestArgList readArgv(Instance instance, int argvPtr, int argc) {
        if (!rangeValid(instance, argvPtr, argc * 4)) {
            return new GuestArgList(List.of(), HostAbi.EFAULT);
        }
        List<String> result = new ArrayList<>(argc);
        int totalBytes = 0;
        for (int i = 0; i < argc; i++) {
            int strPtr = (int) readI32(instance, argvPtr + i * 4);
            if (strPtr <= 0) {
                return new GuestArgList(List.of(), HostAbi.EFAULT);
            }
            GuestString arg = readGuestCString(instance, strPtr, HostAbi.MAX_ARGV_BYTES);
            if (arg.error() != 0) {
                return new GuestArgList(List.of(), arg.error());
            }
            totalBytes += arg.value().getBytes(StandardCharsets.UTF_8).length;
            if (totalBytes > HostAbi.MAX_ARGV_BYTES) {
                return new GuestArgList(List.of(), HostAbi.E2BIG);
            }
            result.add(arg.value());
        }
        return new GuestArgList(result, 0);
    }

    private static GuestString readGuestCString(Instance instance, int ptr, int maxBytes) {
        long size = memorySize(instance);
        if (ptr <= 0 || ptr >= size) {
            return new GuestString(null, HostAbi.EFAULT);
        }
        long available = size - ptr;
        int max = (int) Math.min(available, (long) maxBytes + 1L);
        byte[] bytes = instance.memory().readBytes(ptr, max);
        int end = 0;
        while (end < bytes.length && bytes[end] != 0) {
            end++;
        }
        if (end >= bytes.length) {
            // Ran out of readable memory before finding a terminator: only a full
            // maxBytes+1 window without NUL is a length violation (E2BIG).
            if (available <= maxBytes) {
                return new GuestString(null, HostAbi.EFAULT);
            }
            return new GuestString(null, HostAbi.E2BIG);
        }
        if (end > maxBytes) {
            return new GuestString(null, HostAbi.E2BIG);
        }
        try {
            return new GuestString(EditorLimits.decodeStrictUtf8(Arrays.copyOf(bytes, end)), 0);
        } catch (CharacterCodingException e) {
            return new GuestString(null, HostAbi.EINVAL);
        }
    }

    private static void writeErrorText(Instance instance, int ptr, int cap, String message) {
        if (cap <= 0) {
            return;
        }
        String safe = EditorLimits.truncateUtf8(message == null ? "" : message, cap - 1);
        byte[] bytes = safe.getBytes(StandardCharsets.UTF_8);
        byte[] terminated = new byte[bytes.length + 1];
        System.arraycopy(bytes, 0, terminated, 0, bytes.length);
        instance.memory().write(ptr, terminated);
    }

    private static String selectExport(Instance instance, WasmModule module) {
        for (String candidate : List.of("_start", "run", "main")) {
            FunctionType type = typeOf(instance, candidate);
            if (type != null && type.params().isEmpty()) {
                return candidate;
            }
        }
        ExportSection exports = module.exportSection();
        for (int i = 0; i < exports.exportCount(); i++) {
            Export export = exports.getExport(i);
            if (export.exportType() != ExternalType.FUNCTION) {
                continue;
            }
            FunctionType type = typeOf(instance, export.name());
            if (type != null && type.params().isEmpty()) {
                return export.name();
            }
        }
        return null;
    }

    private static FunctionType typeOf(Instance instance, String name) {
        try {
            return instance.exportType(name);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static long memorySize(Instance instance) {
        return (long) instance.memory().pages() * PAGE_SIZE;
    }

    private static String readString(Instance instance, int ptr, int len) {
        if (ptr < 0 || len < 0 || (long) ptr + len > memorySize(instance)) {
            throw new IllegalArgumentException("guest memory access out of bounds");
        }
        if (len == 0) {
            return "";
        }
        return instance.memory().readString(ptr, len);
    }

    /** Reads a NUL-terminated guest string starting at {@code ptr} (bounded by memory size). */
    private static String readCString(Instance instance, int ptr) {
        long size = memorySize(instance);
        if (ptr < 0 || ptr >= size) {
            throw new IllegalArgumentException("guest memory access out of bounds");
        }
        int max = (int) Math.min(size - ptr, 8192);
        byte[] bytes = instance.memory().readBytes(ptr, max);
        int end = 0;
        while (end < bytes.length && bytes[end] != 0) {
            end++;
        }
        return new String(bytes, 0, end, StandardCharsets.UTF_8);
    }

    private static long readI32(Instance instance, int ptr) {
        byte[] bytes = readBytes(instance, ptr, 4);
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    private static byte[] readBytes(Instance instance, int ptr, int len) {
        if (ptr < 0 || len < 0 || (long) ptr + len > memorySize(instance)) {
            throw new IllegalArgumentException("guest memory access out of bounds");
        }
        return len == 0 ? new byte[0] : instance.memory().readBytes(ptr, len);
    }

    /** Copies up to {@code bufLen} bytes into guest memory and returns the number written. */
    private static int writeBytes(Instance instance, int ptr, int bufLen, byte[] data) {
        if (bufLen < 0) {
            return 0;
        }
        long available = memorySize(instance) - ptr;
        if (ptr < 0 || available <= 0) {
            return 0;
        }
        int count = (int) Math.min(Math.min((long) data.length, (long) bufLen), available);
        if (count > 0) {
            instance.memory().write(ptr, Arrays.copyOf(data, count));
        }
        return count;
    }

    private static int writeString(Instance instance, int ptr, int bufLen, byte[] data) {
        return writeBytes(instance, ptr, bufLen, data);
    }

    private static boolean hasInterruptCause(Throwable throwable) {
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth++ < 16) {
            if (current instanceof RunGuard.CancelledException
                    || current instanceof ChicoryInterruptedException
                    || current instanceof InterruptedException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static String shortMessage(Throwable throwable) {
        if (throwable instanceof WasiExitException exit) {
            return "exit code " + exit.exitCode();
        }
        String message = throwable.getMessage();
        if (message == null || message.isBlank()) {
            message = throwable.getClass().getSimpleName();
        }
        message = message.replace('\r', ' ').replace('\n', ' ').trim();
        if (message.length() > 300) {
            message = message.substring(0, 300) + "...";
        }
        return message;
    }

    private static final class SinkOutputStream extends OutputStream {
        private final Consumer<String> sink;
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();

        private SinkOutputStream(Consumer<String> sink) {
            this.sink = sink;
        }

        @Override
        public void write(int b) {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) {
            if (len <= 0) {
                return;
            }
            pending.write(b, off, len);
            byte[] bytes = pending.toByteArray();
            int complete = completeUtf8Length(bytes);
            if (complete > 0) {
                sink.accept(new String(bytes, 0, complete, StandardCharsets.UTF_8));
            }
            pending.reset();
            if (complete < bytes.length) {
                pending.write(bytes, complete, bytes.length - complete);
            }
        }

        /** Returns the length of the prefix that consists of complete UTF-8 characters. */
        private static int completeUtf8Length(byte[] bytes) {
            int index = 0;
            while (index < bytes.length) {
                int lead = bytes[index] & 0xFF;
                int size;
                if (lead < 0x80) {
                    size = 1;
                } else if ((lead & 0xE0) == 0xC0) {
                    size = 2;
                } else if ((lead & 0xF0) == 0xE0) {
                    size = 3;
                } else if ((lead & 0xF8) == 0xF0) {
                    size = 4;
                } else {
                    size = 1;
                }
                if (index + size > bytes.length) {
                    break;
                }
                boolean valid = true;
                for (int i = 1; i < size; i++) {
                    if ((bytes[index + i] & 0xC0) != 0x80) {
                        valid = false;
                        break;
                    }
                }
                if (!valid) {
                    index++;
                    continue;
                }
                index += size;
            }
            return index;
        }
    }
}
