package com.example.examplemod.wasm;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

class WasmRunnerTest {
    @Test
    void runsExportedFunction() throws Exception {
        List<String> output = WasmRunner.submit("""
                (module
                  (func (export "run") (result i32)
                    i32.const 40
                    i32.const 2
                    i32.add))
                """).get(10, TimeUnit.SECONDS);
        assertTrue(output.stream().anyMatch(line -> line.contains("i32 42")), output.toString());
    }

    @Test
    void reportsErrors() throws Exception {
        List<String> output = WasmRunner.submit("(module (func (export \"run\") unreachable))").get(10, TimeUnit.SECONDS);
        assertTrue(output.stream().anyMatch(line -> line.startsWith("ERROR")), output.toString());
    }
}
