package com.example.wasmtest.network;

import java.util.ArrayList;
import java.util.List;

/**
 * SSRF guard for the future internet card. Pure literal parsing only: host names are never
 * resolved through DNS here, so validation is fast, deterministic and safe to unit test
 * offline; callers must re-validate the resolved address of a name before connecting.
 *
 * <p>Blocked: {@code localhost} (and {@code *.localhost}), {@code 0.0.0.0/8},
 * {@code 10.0.0.0/8}, {@code 127.0.0.0/8}, {@code 172.16.0.0/12}, {@code 192.168.0.0/16},
 * {@code 169.254.0.0/16} (includes the cloud metadata address {@code 169.254.169.254}),
 * IPv6 {@code ::1}, {@code ::}, {@code fc00::/7} unique-local, {@code fe80::/10} link-local,
 * and IPv4-mapped IPv6 forms of blocked IPv4 addresses. Malformed IP literals are treated
 * as blocked; {@code null}/empty input is blocked too.</p>
 */
public final class SsrfGuard {
    private SsrfGuard() {
    }

    /** True when the host must not be contacted (private/loopback/link-local/malformed). */
    public static boolean isBlockedAddress(String host) {
        if (host == null) {
            return true;
        }
        String value = host.trim();
        if (value.isEmpty()) {
            return true;
        }
        // Strip URL-ish decorations a caller might have left attached.
        if (value.startsWith("[")) {
            int close = value.indexOf(']');
            value = close >= 0 ? value.substring(1, close) : value.substring(1);
        }
        int zone = value.indexOf('%');
        if (zone >= 0) {
            value = value.substring(0, zone);
        }
        String lower = value.toLowerCase(java.util.Locale.ROOT);
        if (lower.equals("localhost") || lower.endsWith(".localhost")) {
            return true;
        }
        if (value.contains(":")) {
            return isBlockedIpv6(value);
        }
        if (looksLikeIpv4(value)) {
            int[] octets = parseIpv4(value);
            return octets == null || isBlockedIpv4(octets);
        }
        // Anything left is treated as a host name (letters, digits, hyphens, dots).
        return !isPlausibleHostName(lower);
    }

    /** True when the host passes the guard. */
    public static boolean isAllowedAddress(String host) {
        return !isBlockedAddress(host);
    }

    private static boolean looksLikeIpv4(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (!Character.isDigit(c) && c != '.') {
                return false;
            }
        }
        return value.indexOf('.') >= 0;
    }

    /** Strict dotted-quad decimal parser; returns {@code null} for anything malformed. */
    private static int[] parseIpv4(String value) {
        String[] parts = value.split("\\.", -1);
        if (parts.length != 4) {
            return null;
        }
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3) {
                return null;
            }
            int octet;
            try {
                octet = Integer.parseInt(part);
            } catch (NumberFormatException e) {
                return null;
            }
            if (octet < 0 || octet > 255 || !part.equals(Integer.toString(octet))) {
                return null;
            }
            octets[i] = octet;
        }
        return octets;
    }

    private static boolean isBlockedIpv4(int[] o) {
        if (o[0] == 0 || o[0] == 10 || o[0] == 127) {
            return true;
        }
        if (o[0] == 172 && o[1] >= 16 && o[1] <= 31) {
            return true;
        }
        if (o[0] == 192 && o[1] == 168) {
            return true;
        }
        return o[0] == 169 && o[1] == 254;
    }

    private static boolean isBlockedIpv6(String value) {
        int[] groups = parseIpv6(value);
        if (groups == null) {
            return true;
        }
        boolean allZero = true;
        boolean loopback = groups[7] == 1;
        for (int i = 0; i < 8; i++) {
            if (groups[i] != 0) {
                allZero = false;
                if (i < 7) {
                    loopback = false;
                }
            }
        }
        if (allZero || loopback) {
            return true;
        }
        // fc00::/7 unique local: first byte 1111110x.
        if ((groups[0] & 0xFE00) == 0xFC00) {
            return true;
        }
        // fe80::/10 link local.
        if ((groups[0] & 0xFFC0) == 0xFE80) {
            return true;
        }
        // IPv4-mapped ::ffff:a.b.c.d (groups 0..4 zero, group5 0xffff).
        if (groups[0] == 0 && groups[1] == 0 && groups[2] == 0 && groups[3] == 0
                && groups[4] == 0 && groups[5] == 0xFFFF) {
            int[] v4 = new int[]{(groups[6] >> 8) & 0xFF, groups[6] & 0xFF,
                    (groups[7] >> 8) & 0xFF, groups[7] & 0xFF};
            return isBlockedIpv4(v4);
        }
        return false;
    }

    /**
     * Minimal IPv6 literal parser supporting {@code ::} compression and one embedded
     * dotted-quad IPv4 tail. Returns the eight 16-bit groups or {@code null} if malformed.
     */
    private static int[] parseIpv6(String value) {
        String address = value;
        // Embedded IPv4 tail, e.g. ::ffff:127.0.0.1 -> convert last 32 bits to two groups.
        int lastColon = address.lastIndexOf(':');
        if (lastColon >= 0 && address.indexOf('.', lastColon) >= 0) {
            int[] v4 = parseIpv4(address.substring(lastColon + 1));
            if (v4 == null) {
                return null;
            }
            address = address.substring(0, lastColon + 1)
                    + Integer.toHexString((v4[0] << 8) | v4[1])
                    + ":" + Integer.toHexString((v4[2] << 8) | v4[3]);
        }
        int doubleColon = address.indexOf("::");
        if (doubleColon != address.lastIndexOf("::")) {
            return null;
        }
        List<Integer> head = parseHextets(address, 0, doubleColon < 0 ? address.length() : doubleColon);
        List<Integer> tail = doubleColon < 0
                ? List.of()
                : parseHextets(address, doubleColon + 2, address.length());
        if (head == null || tail == null) {
            return null;
        }
        int[] groups = new int[8];
        if (doubleColon < 0) {
            if (head.size() != 8) {
                return null;
            }
            for (int i = 0; i < 8; i++) {
                groups[i] = head.get(i);
            }
            return groups;
        }
        int missing = 8 - head.size() - tail.size();
        if (missing < 0) {
            return null;
        }
        int index = 0;
        for (int group : head) {
            groups[index++] = group;
        }
        index += missing;
        for (int group : tail) {
            groups[index++] = group;
        }
        return groups;
    }

    private static List<Integer> parseHextets(String address, int from, int to) {
        List<Integer> groups = new ArrayList<>();
        if (from >= to) {
            return groups;
        }
        for (String part : address.substring(from, to).split(":", -1)) {
            if (part.isEmpty() || part.length() > 4) {
                return null;
            }
            int group;
            try {
                group = Integer.parseInt(part, 16);
            } catch (NumberFormatException e) {
                return null;
            }
            if (group < 0 || group > 0xFFFF) {
                return null;
            }
            groups.add(group);
        }
        return groups;
    }

    private static boolean isPlausibleHostName(String lower) {
        if (lower.length() > 253) {
            return false;
        }
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return !lower.startsWith("-") && !lower.startsWith(".") && !lower.endsWith("-");
    }
}
