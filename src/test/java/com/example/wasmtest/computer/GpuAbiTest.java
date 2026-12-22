package com.example.wasmtest.computer;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** End-to-end tests of the {@code env.gpu_*} host primitives. */
class GpuAbiTest {
    private static ComputerRuntime.RunResult runGpu(String wat, GpuScreenBuffer screen) {
        return ComputerRuntime.execute("gpu.wat", wat.getBytes(StandardCharsets.UTF_8), List.of(),
                new ComputerFilesystem(), text -> {
                }, ComputerRuntime.ExecutionLimits.defaults(), new RunGuard(), List.of(), null, screen);
    }

    @Test
    void gpuPrimitivesDrawOnSharedBuffer() {
        GpuScreenBuffer screen = new GpuScreenBuffer(20, 5);
        String wat = """
                (module
                  (import "env" "gpu_size" (func $size (result i32)))
                  (import "env" "gpu_set_fg" (func $fg (param i32) (result i32)))
                  (import "env" "gpu_set_bg" (func $bg (param i32) (result i32)))
                  (import "env" "gpu_set_text" (func $text (param i32 i32 i32 i32) (result i32)))
                  (import "env" "gpu_fill" (func $fill (param i32 i32 i32 i32 i32) (result i32)))
                  (import "env" "gpu_copy" (func $copy (param i32 i32 i32 i32 i32 i32) (result i32)))
                  (import "env" "gpu_set_cursor" (func $cursor (param i32 i32 i32) (result i32)))
                  (memory (export "memory") 1)
                  (data (i32.const 0) "AB")
                  (func (export "run")
                    (if (i32.ne (call $size) (i32.const 327700)) (then (unreachable)))
                    (if (i32.ne (call $fg (i32.const 287454020)) (i32.const 0)) (then (unreachable)))
                    (if (i32.ne (call $bg (i32.const 1432778632)) (i32.const 0)) (then (unreachable)))
                    (if (i32.ne (call $text (i32.const 1) (i32.const 1) (i32.const 0) (i32.const 2)) (i32.const 2))
                      (then (unreachable)))
                    (if (i32.ne (call $fill (i32.const 0) (i32.const 0) (i32.const 3) (i32.const 1) (i32.const 42)) (i32.const 0))
                      (then (unreachable)))
                    (if (i32.ne (call $copy (i32.const 0) (i32.const 0) (i32.const 3) (i32.const 1) (i32.const 0) (i32.const 2)) (i32.const 0))
                      (then (unreachable)))
                    (if (i32.ne (call $cursor (i32.const 4) (i32.const 3) (i32.const 1)) (i32.const 0))
                      (then (unreachable)))))
                """;
        ComputerRuntime.RunResult result = runGpu(wat, screen);
        assertTrue(result.ok(), result.error());
        assertTrue(screen.isProgramOwned());
        assertEquals(20, screen.width());
        assertEquals(5, screen.height());
        assertEquals(4, screen.cursorX());
        assertEquals(3, screen.cursorY());
        assertTrue(screen.cursorVisible());

        GpuScreenBuffer.Snapshot snapshot = screen.snapshot();
        assertEquals('*', snapshot.codepointAt(0, 0));
        assertEquals('*', snapshot.codepointAt(2, 0));
        assertEquals(GpuScreenBuffer.SPACE, snapshot.codepointAt(3, 0));
        assertEquals('A', snapshot.codepointAt(1, 1));
        assertEquals('B', snapshot.codepointAt(2, 1));
        assertEquals('*', snapshot.codepointAt(0, 2));
        assertEquals('*', snapshot.codepointAt(2, 2));
        assertEquals(0x11223344, snapshot.foregrounds()[1 * 20 + 1]);
        assertEquals(0x55667788, snapshot.backgrounds()[1 * 20 + 1]);
    }

    @Test
    void gpuPrimitivesValidateArgumentsAndGuestMemory() {
        GpuScreenBuffer screen = new GpuScreenBuffer(20, 5);
        String wat = """
                (module
                  (import "env" "gpu_set_text" (func $text (param i32 i32 i32 i32) (result i32)))
                  (import "env" "gpu_fill" (func $fill (param i32 i32 i32 i32 i32) (result i32)))
                  (import "env" "gpu_copy" (func $copy (param i32 i32 i32 i32 i32 i32) (result i32)))
                  (import "env" "gpu_set_cursor" (func $cursor (param i32 i32 i32) (result i32)))
                  (memory (export "memory") 1)
                  (func (export "run")
                    (if (i32.ne (call $text (i32.const 20) (i32.const 0) (i32.const 0) (i32.const 0))
                                 (i32.const -106)) (then (unreachable)))
                    (if (i32.ne (call $text (i32.const 0) (i32.const 0) (i32.const 2147483647) (i32.const 1))
                                 (i32.const -111)) (then (unreachable)))
                    (if (i32.ne (call $fill (i32.const 0) (i32.const 0) (i32.const -1) (i32.const 1) (i32.const 42))
                                 (i32.const -106)) (then (unreachable)))
                    (if (i32.ne (call $fill (i32.const 0) (i32.const 0) (i32.const 1) (i32.const 1) (i32.const 55296))
                                 (i32.const -106)) (then (unreachable)))
                    (if (i32.ne (call $copy (i32.const 0) (i32.const 0) (i32.const 21) (i32.const 1)
                                             (i32.const 0) (i32.const 0)) (i32.const -106))
                      (then (unreachable)))
                    (if (i32.ne (call $cursor (i32.const 20) (i32.const 0) (i32.const 1))
                                 (i32.const -106)) (then (unreachable)))))
                """;
        ComputerRuntime.RunResult result = runGpu(wat, screen);
        assertTrue(result.ok(), result.error());
        assertFalse(screen.isProgramOwned(), "failed GPU calls must not take ownership of the screen");
        assertEquals(GpuScreenBuffer.SPACE, screen.snapshot().codepointAt(0, 0));
    }

    @Test
    void gpuSizeWorksWithAnImplicitDefaultBuffer() {
        String wat = """
                (module
                  (import "env" "gpu_size" (func $size (result i32)))
                  (func (export "run")
                    (if (i32.ne (call $size) (i32.const 1638480)) (then (unreachable)))))
                """;
        ComputerRuntime.RunResult result = ComputerRuntime.execute("gpu-default.wat",
                wat.getBytes(StandardCharsets.UTF_8), List.of(), new ComputerFilesystem(), text -> {
                });
        assertTrue(result.ok(), result.error());
    }
}
