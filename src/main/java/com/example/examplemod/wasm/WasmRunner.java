package com.example.examplemod.wasm;

import com.dylibso.chicory.runtime.ExportFunction;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Store;
import com.dylibso.chicory.wabt.Wat2Wasm;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.Export;
import com.dylibso.chicory.wasm.types.ExportSection;
import com.dylibso.chicory.wasm.types.ExternalType;
import com.dylibso.chicory.wasm.types.FunctionType;
import com.dylibso.chicory.wasm.types.ValType;
import com.dylibso.chicory.wasi.WasiOptions;
import com.dylibso.chicory.wasi.WasiPreview1;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Runs WebAssembly modules in a background thread so the game never freezes.
 * WAT source is compiled on the fly with the WABT port shipped by Chicory.
 */
public final class WasmRunner {
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "wasm-runner");
        thread.setDaemon(true);
        return thread;
    });

    private WasmRunner() {
    }

    /** Submits WAT source for execution and returns a future with the log lines. */
    public static Future<List<String>> submit(String source) {
        return EXECUTOR.submit(() -> run(source));
    }

    private static List<String> run(String source) {
        List<String> lines = new ArrayList<>();
        ByteArrayOutputStream programOutput = new ByteArrayOutputStream();
        try {
            byte[] wasm = Wat2Wasm.parse(source);
            WasmModule module = Parser.parse(wasm);

            Store store = new Store();
            WasiOptions wasiOptions = WasiOptions.builder()
                    .withStdout(programOutput, false)
                    .withStderr(programOutput, false)
                    .withThrowOnExit0(false)
                    .build();
            try (WasiPreview1 wasi = WasiPreview1.builder().withOptions(wasiOptions).build()) {
                store.addFunction(wasi.toHostFunctions());
                Instance instance = store.instantiate("wasm-test", module);

                String exportName = selectExport(instance, module);
                if (exportName == null) {
                    lines.add("ERROR: no exported function without parameters found");
                } else {
                    FunctionType type = instance.exportType(exportName);
                    lines.add("call " + exportName + type.params() + " -> " + type.returns());
                    ExportFunction function = instance.export(exportName);
                    long[] results = function.apply();
                    for (int i = 0; i < results.length; i++) {
                        ValType returnType = type.returns().get(i);
                        lines.add("result[" + i + "] " + returnType.name() + " = " + format(returnType, results[i]));
                    }
                }
            }
        } catch (Throwable t) {
            lines.add("ERROR: " + t);
        }

        String captured = programOutput.toString(StandardCharsets.UTF_8);
        if (!captured.isEmpty()) {
            lines.add("--- program output ---");
            captured.lines().forEach(lines::add);
        }
        return lines;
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

    private static String format(ValType type, long value) {
        if (ValType.I32.equals(type)) {
            return value + " (i32 " + (int) value + ")";
        }
        if (ValType.I64.equals(type)) {
            return Long.toString(value);
        }
        if (ValType.F32.equals(type)) {
            return Float.toString(Float.intBitsToFloat((int) value));
        }
        if (ValType.F64.equals(type)) {
            return Double.toString(Double.longBitsToDouble(value));
        }
        return "0x" + Long.toHexString(value);
    }
}
