package com.example.wasmtest;

import java.lang.reflect.Method;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Central error/diagnostic log for the mod.
 *
 * <p>Every message is written to the Minecraft log (through SLF4J when it is present,
 * otherwise to {@code java.util.logging} so pure JUnit tests keep working) and kept in a
 * bounded in-memory ring buffer. The WASM-OS shell exposes that buffer through the
 * host-side {@code logs} command, so errors can be inspected without leaving the game.</p>
 */
public final class ModLog {
    public static final int MAX_ENTRIES = 200;
    public static final int MAX_ENTRY_LENGTH = 320;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final ArrayDeque<String> RECENT = new ArrayDeque<>();
    private static final Logger FALLBACK = Logger.getLogger("WasmComputers");

    // SLF4J is looked up reflectively: the pure-Java test classpath does not ship it.
    private static final Object SLF4J_LOGGER;
    private static final Method SLF4J_INFO;
    private static final Method SLF4J_INFO_ERROR;
    private static final Method SLF4J_WARN;
    private static final Method SLF4J_WARN_ERROR;
    private static final Method SLF4J_ERROR;
    private static final Method SLF4J_ERROR_ERROR;

    static {
        Object logger = null;
        Method info = null;
        Method infoError = null;
        Method warn = null;
        Method warnError = null;
        Method error = null;
        Method errorError = null;
        try {
            Class<?> factory = Class.forName("org.slf4j.LoggerFactory");
            logger = factory.getMethod("getLogger", String.class).invoke(null, "WasmComputers");
            Class<?> type = Class.forName("org.slf4j.Logger");
            info = type.getMethod("info", String.class);
            infoError = type.getMethod("info", String.class, Throwable.class);
            warn = type.getMethod("warn", String.class);
            warnError = type.getMethod("warn", String.class, Throwable.class);
            error = type.getMethod("error", String.class);
            errorError = type.getMethod("error", String.class, Throwable.class);
        } catch (Throwable ignored) {
            logger = null;
            info = null;
            infoError = null;
            warn = null;
            warnError = null;
            error = null;
            errorError = null;
        }
        SLF4J_LOGGER = logger;
        SLF4J_INFO = info;
        SLF4J_INFO_ERROR = infoError;
        SLF4J_WARN = warn;
        SLF4J_WARN_ERROR = warnError;
        SLF4J_ERROR = error;
        SLF4J_ERROR_ERROR = errorError;
    }

    private ModLog() {
    }

    public static void info(String message) {
        log(Level.INFO, "INFO", message, null);
    }

    public static void warn(String message) {
        log(Level.WARNING, "WARN", message, null);
    }

    public static void warn(String message, Throwable error) {
        log(Level.WARNING, "WARN", message, error);
    }

    public static void error(String message) {
        log(Level.SEVERE, "ERROR", message, null);
    }

    public static void error(String message, Throwable error) {
        log(Level.SEVERE, "ERROR", message, error);
    }

    private static void log(Level level, String label, String message, Throwable error) {
        String text = message == null ? "" : message;
        String detail = text;
        if (error != null) {
            String cause = error.getClass().getSimpleName();
            if (error.getMessage() != null && !error.getMessage().isBlank()) {
                cause += ": " + error.getMessage();
            }
            detail = text + " (" + cause + ")";
        }
        String line = LocalTime.now().format(TIME_FORMAT) + " [" + label + "] " + detail;
        if (line.length() > MAX_ENTRY_LENGTH) {
            line = line.substring(0, MAX_ENTRY_LENGTH - 3) + "...";
        }
        synchronized (RECENT) {
            RECENT.addLast(line);
            while (RECENT.size() > MAX_ENTRIES) {
                RECENT.removeFirst();
            }
        }
        if (SLF4J_LOGGER != null) {
            try {
                Method method = switch (label) {
                    case "ERROR" -> error != null ? SLF4J_ERROR_ERROR : SLF4J_ERROR;
                    case "WARN" -> error != null ? SLF4J_WARN_ERROR : SLF4J_WARN;
                    default -> error != null ? SLF4J_INFO_ERROR : SLF4J_INFO;
                };
                if (method != null) {
                    if (error != null) {
                        method.invoke(SLF4J_LOGGER, text, error);
                    } else {
                        method.invoke(SLF4J_LOGGER, text);
                    }
                    return;
                }
            } catch (Throwable ignored) {
                // Fall back to JUL below.
            }
        }
        FALLBACK.log(level, text, error);
    }

    /** Most recent entries, oldest first. */
    public static List<String> recent() {
        synchronized (RECENT) {
            return List.copyOf(RECENT);
        }
    }

    public static void clear() {
        synchronized (RECENT) {
            RECENT.clear();
        }
    }
}
