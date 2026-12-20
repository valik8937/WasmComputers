package com.example.wasmtest;

import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.config.ModConfigEvent;

/**
 * Server-side resource limits for computer hardware and the embedded WebAssembly runtime.
 *
 * <p>The effective values live in {@link ServerLimits} so pure-Java code and unit tests do
 * not need Forge classes on the classpath. Forge updates {@link ServerLimits} whenever the
 * server config is loaded or reloaded.</p>
 */
@Mod.EventBusSubscriber(modid = WasmComputersMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class Config {
    public static final int DEFAULT_MAX_RAM_MIB = ServerLimits.DEFAULT_MAX_RAM_MIB;
    public static final int DEFAULT_MAX_DISK_SIZE_MIB = ServerLimits.DEFAULT_MAX_DISK_SIZE_MIB;
    public static final int MAX_RAM_LIMIT_MIB = ServerLimits.MAX_RAM_LIMIT_MIB;
    public static final int MAX_DISK_LIMIT_MIB = ServerLimits.MAX_DISK_LIMIT_MIB;

    private static final ForgeConfigSpec.Builder BUILDER = new ForgeConfigSpec.Builder();

    private static final ForgeConfigSpec.IntValue MAX_RAM = BUILDER
            .comment("Maximum total RAM (in MiB) a computer may expose to WebAssembly memory.grow, even if more RAM sticks are installed.")
            .defineInRange("maxRam", DEFAULT_MAX_RAM_MIB, 1, MAX_RAM_LIMIT_MIB);

    private static final ForgeConfigSpec.IntValue MAX_DISK_SIZE = BUILDER
            .comment("Maximum capacity (in MiB) of any single storage drive. Larger nominal drives are capped to this value.")
            .defineInRange("maxDiskSize", DEFAULT_MAX_DISK_SIZE_MIB, 1, MAX_DISK_LIMIT_MIB);

    private static final ForgeConfigSpec.BooleanValue ENABLE_INTERNET_CARD = BUILDER
            .comment("Allows computers with an internet card peripheral to reach the host network. Off by default; the card is not implemented yet and SSRF/private addresses stay blocked when enabled.")
            .define("enableInternetCard", ServerLimits.DEFAULT_INTERNET_CARD_ENABLED);

    private static final ForgeConfigSpec.IntValue HTTP_MAX_RESPONSE_BODY = BUILDER
            .comment("Maximum HTTP response body size (bytes) an internet card may download per request.")
            .defineInRange("httpMaxResponseBodyBytes",
                    (int) ServerLimits.DEFAULT_HTTP_MAX_RESPONSE_BODY_BYTES,
                    (int) ServerLimits.MIN_HTTP_MAX_RESPONSE_BODY_BYTES,
                    (int) ServerLimits.MAX_HTTP_MAX_RESPONSE_BODY_BYTES);

    private static final ForgeConfigSpec.IntValue HTTP_TIMEOUT_MILLIS = BUILDER
            .comment("HTTP timeout budget (milliseconds) for internet card requests.")
            .defineInRange("httpTimeoutMillis",
                    (int) ServerLimits.DEFAULT_HTTP_TIMEOUT_MILLIS,
                    (int) ServerLimits.MIN_HTTP_TIMEOUT_MILLIS,
                    (int) ServerLimits.MAX_HTTP_TIMEOUT_MILLIS);

    private static final ForgeConfigSpec.IntValue HTTP_RATE_PER_MINUTE = BUILDER
            .comment("Maximum HTTP requests per minute per computer for internet cards.")
            .defineInRange("httpRateLimitPerMinute", ServerLimits.DEFAULT_HTTP_RATE_PER_MINUTE,
                    ServerLimits.MIN_HTTP_RATE_PER_MINUTE, ServerLimits.MAX_HTTP_RATE_PER_MINUTE);

    public static final ForgeConfigSpec SPEC = BUILDER.build();

    private Config() {
    }

    public static long maxRamBytes() {
        return ServerLimits.maxRamBytes();
    }

    public static long maxDiskSizeBytes() {
        return ServerLimits.maxDiskSizeBytes();
    }

    @SubscribeEvent
    static void onLoad(final ModConfigEvent event) {
        if (event.getConfig().getSpec() != SPEC) {
            return;
        }
        try {
            ServerLimits.apply(MAX_RAM.get(), MAX_DISK_SIZE.get());
            ServerLimits.setInternetCardEnabled(ENABLE_INTERNET_CARD.get());
            ServerLimits.setHttpLimits(HTTP_MAX_RESPONSE_BODY.get(), HTTP_TIMEOUT_MILLIS.get(),
                    HTTP_RATE_PER_MINUTE.get());
        } catch (IllegalStateException ignored) {
            // Config not loaded yet; keep the safe defaults.
        }
    }
}
