package com.example.wasmtest.network;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SSRF guard: private, loopback, link-local and metadata addresses must be blocked. */
class SsrfGuardTest {
    @Test
    void blocksPrivateLoopbackAndMetadataAddresses() {
        String[] blocked = {
                "localhost", "LOCALHOST", "foo.localhost", "a.b.localhost",
                "127.0.0.1", "127.9.9.9", "127.255.0.1",
                "10.0.0.1", "10.255.255.1",
                "172.16.0.1", "172.21.3.4", "172.31.255.255",
                "192.168.0.1", "192.168.1.100",
                "169.254.169.254", "169.254.1.1",
                "0.0.0.0", "0.1.2.3",
                "::1", "0:0:0:0:0:0:0:1", "::",
                "fd00::1", "fc12:3456::1",
                "fe80::1", "fe80::202:b3ff:fe1e:8329",
                "::ffff:127.0.0.1", "::ffff:10.0.0.1", "::ffff:192.168.1.1",
                "[::1]",
        };
        for (String host : blocked) {
            assertTrue(SsrfGuard.isBlockedAddress(host), "must block: " + host);
            assertFalse(SsrfGuard.isAllowedAddress(host), "must not allow: " + host);
        }
    }

    @Test
    void allowsPublicAddressesAndHostNames() {
        String[] allowed = {
                "8.8.8.8", "1.1.1.1",
                "172.15.0.1", "172.32.0.1",
                "192.167.1.1", "11.0.0.1", "169.253.0.1",
                "2001:4860:4860::8888", "2606:4700:4700::1111",
                "::ffff:8.8.8.8",
                "example.com", "sub.domain.example.org", "wasm-os.example",
        };
        for (String host : allowed) {
            assertFalse(SsrfGuard.isBlockedAddress(host), "must allow: " + host);
            assertTrue(SsrfGuard.isAllowedAddress(host), "must not block: " + host);
        }
    }

    @Test
    void malformedLiteralsAreBlocked() {
        String[] invalid = {"999.1.1.1", "256.256.256.256", "127.0.0", "1.2.3.4.5", "", "  "};
        for (String host : invalid) {
            assertTrue(SsrfGuard.isBlockedAddress(host), "malformed must block: '" + host + "'");
        }
        assertTrue(SsrfGuard.isBlockedAddress(null));
    }
}
