package com.example.wasmtest.i18n;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Both bundled locales must stay in sync: same keys, no empties, same placeholders. */
class LocalizationParityTest {
    private static int placeholders(String value) {
        int count = 0;
        for (int i = 0; i + 1 < value.length(); i++) {
            if (value.charAt(i) == '%' && (value.charAt(i + 1) == 's' || value.charAt(i + 1) == 'd')) {
                count++;
            }
        }
        return count;
    }

    @Test
    void englishAndUkrainianKeysMatch() {
        Map<String, String> en = ModLang.loadStrings("/assets/wasmtest/lang/en_us.json");
        Map<String, String> uk = ModLang.loadStrings("/assets/wasmtest/lang/uk_ua.json");
        assertFalse(en.isEmpty(), "en_us.json must load");
        assertFalse(uk.isEmpty(), "uk_ua.json must load");

        Set<String> onlyEn = new TreeSet<>(en.keySet());
        onlyEn.removeAll(uk.keySet());
        Set<String> onlyUk = new TreeSet<>(uk.keySet());
        onlyUk.removeAll(en.keySet());
        assertEquals(Set.of(), onlyEn, "keys missing from uk_ua.json");
        assertEquals(Set.of(), onlyUk, "keys missing from en_us.json");

        for (String key : en.keySet()) {
            assertFalse(en.get(key).isBlank(), "empty en value for " + key);
            assertFalse(uk.get(key).isBlank(), "empty uk value for " + key);
            assertEquals(placeholders(en.get(key)), placeholders(uk.get(key)),
                    "placeholder count mismatch for " + key);
        }
    }

    @Test
    void legacyComputerKeysAreGone() {
        Map<String, String> en = ModLang.loadStrings("/assets/wasmtest/lang/en_us.json");
        Map<String, String> uk = ModLang.loadStrings("/assets/wasmtest/lang/uk_ua.json");
        assertFalse(en.containsKey("item.wasmtest.wasm_computer"));
        assertFalse(uk.containsKey("item.wasmtest.wasm_computer"));
    }

    @Test
    void terminalKeysResolveWithArguments() {
        String en = ModLang.tr("shell.wasmtest.unknown_command", "nope");
        assertTrue(en.contains("nope"), en);
        assertTrue(ModLang.tr("hardware.wasmtest.bios").contains("BIOS"), "hardware keys must resolve");
    }
}
