package com.example.wasmtest.i18n;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Small, dependency-free localization helper for server-side terminal strings.
 *
 * <p>Minecraft's {@link net.minecraft.network.chat.Component#translatable} resolves keys on
 * the client, but terminal transcripts are stored and synchronized on the server as plain
 * strings. This helper reads the bundled English language file so server messages still
 * come from the translation resources (keeping {@code en_us.json} and {@code uk_ua.json}
 * in sync) and can be unit tested without bootstrapping Minecraft.</p>
 */
public final class ModLang {
    private static final String DEFAULT_LANGUAGE = "/assets/wasmtest/lang/en_us.json";
    private static final Map<String, String> STRINGS = loadStrings(DEFAULT_LANGUAGE);

    private ModLang() {
    }

    public static String tr(String key, Object... args) {
        String pattern = STRINGS.getOrDefault(key, key);
        if (args == null || args.length == 0) {
            return pattern;
        }
        try {
            return String.format(Locale.ROOT, pattern, args);
        } catch (RuntimeException ignored) {
            return pattern;
        }
    }

    /** Human readable binary size such as {@code "16 MiB"} or {@code "512 KiB"}. */
    public static String formatBytes(long bytes) {
        if (bytes >= 1024L * 1024L) {
            double mib = bytes / (1024.0D * 1024.0D);
            if (Math.abs(mib - Math.rint(mib)) < 1.0E-6D) {
                return String.format(Locale.ROOT, "%d MiB", Math.round(mib));
            }
            return String.format(Locale.ROOT, "%.1f MiB", mib);
        }
        if (bytes >= 1024L) {
            double kib = bytes / 1024.0D;
            if (Math.abs(kib - Math.rint(kib)) < 1.0E-6D) {
                return String.format(Locale.ROOT, "%d KiB", Math.round(kib));
            }
            return String.format(Locale.ROOT, "%.1f KiB", kib);
        }
        return bytes + " B";
    }

    /** Visible for tests: loads a flat JSON object of string translations. */
    public static Map<String, String> loadStrings(String resourcePath) {
        try (InputStream in = ModLang.class.getResourceAsStream(resourcePath)) {
            if (in == null) {
                return Map.of();
            }
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return Collections.unmodifiableMap(parseFlatJson(json));
        } catch (IOException e) {
            return Map.of();
        }
    }

    static Map<String, String> parseFlatJson(String json) {
        Map<String, String> result = new LinkedHashMap<>();
        int[] pos = {0};
        skipWhitespace(json, pos);
        expect(json, pos, '{');
        skipWhitespace(json, pos);
        if (peek(json, pos) == '}') {
            pos[0]++;
            return result;
        }
        while (true) {
            skipWhitespace(json, pos);
            String key = readString(json, pos);
            skipWhitespace(json, pos);
            expect(json, pos, ':');
            skipWhitespace(json, pos);
            String value = readString(json, pos);
            result.put(key, value);
            skipWhitespace(json, pos);
            char next = peek(json, pos);
            if (next == ',') {
                pos[0]++;
                continue;
            }
            if (next == '}') {
                pos[0]++;
                return result;
            }
            throw new IllegalArgumentException("Malformed language JSON near offset " + pos[0]);
        }
    }

    private static void skipWhitespace(String text, int[] pos) {
        while (pos[0] < text.length() && Character.isWhitespace(text.charAt(pos[0]))) {
            pos[0]++;
        }
    }

    private static char peek(String text, int[] pos) {
        return pos[0] < text.length() ? text.charAt(pos[0]) : '\0';
    }

    private static void expect(String text, int[] pos, char expected) {
        if (peek(text, pos) != expected) {
            throw new IllegalArgumentException("Expected '" + expected + "' at offset " + pos[0]);
        }
        pos[0]++;
    }

    private static String readString(String text, int[] pos) {
        expect(text, pos, '"');
        StringBuilder out = new StringBuilder();
        while (pos[0] < text.length()) {
            char c = text.charAt(pos[0]++);
            if (c == '"') {
                return out.toString();
            }
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (pos[0] >= text.length()) {
                break;
            }
            char esc = text.charAt(pos[0]++);
            switch (esc) {
                case '"' -> out.append('"');
                case '\\' -> out.append('\\');
                case '/' -> out.append('/');
                case 'b' -> out.append('\b');
                case 'f' -> out.append('\f');
                case 'n' -> out.append('\n');
                case 'r' -> out.append('\r');
                case 't' -> out.append('\t');
                case 'u' -> {
                    if (pos[0] + 4 > text.length()) {
                        throw new IllegalArgumentException("Truncated unicode escape");
                    }
                    String hex = text.substring(pos[0], pos[0] + 4);
                    pos[0] += 4;
                    out.append((char) Integer.parseInt(hex, 16));
                }
                default -> throw new IllegalArgumentException("Unsupported escape \\" + esc);
            }
        }
        throw new IllegalArgumentException("Unterminated JSON string");
    }
}
