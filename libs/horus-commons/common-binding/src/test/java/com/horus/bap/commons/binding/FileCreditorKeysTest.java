package com.horus.bap.commons.binding;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileCreditorKeysTest {

    private static String b64(String seed) {
        return Base64.getEncoder().encodeToString((seed + "-0123456789-0123456789-0123456789").getBytes());
    }

    @Test
    void aTenantHasItsOwnActiveKeyAndRetiredKeysStayFindable(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("keys.properties");
        Files.writeString(f, "active.bank-a=k2\nkey.bank-a.k1=" + b64("a1") + "\nkey.bank-a.k2=" + b64("a2") + "\nactive.bank-b=k1\nkey.bank-b.k1="
                + b64("b1") + "\n");
        var keys = new FileCreditorKeys(f);
        assertEquals("k2", keys.active("bank-a").orElseThrow().kid());
        assertEquals("k1", keys.find("bank-a", "k1").orElseThrow().kid(), "the retired key still checks an older order");
        assertEquals("k1", keys.active("bank-b").orElseThrow().kid());
        assertTrue(keys.find("bank-b", "k2").isEmpty(), "a key of another tenant is not found");
        assertTrue(keys.active("bank-c").isEmpty());
        assertTrue(keys.find("bank-a", "k9").isEmpty());
    }

    @Test
    void aRotationIsPickedUpWithoutARestart(@TempDir Path dir) throws Exception {
        Path f = dir.resolve("keys.properties");
        Files.writeString(f, "active.bank-a=k1\nkey.bank-a.k1=" + b64("a1") + "\n");
        Files.setLastModifiedTime(f, FileTime.from(Instant.parse("2026-12-01T00:00:00Z")));
        var keys = new FileCreditorKeys(f);
        assertEquals("k1", keys.active("bank-a").orElseThrow().kid());
        Files.writeString(f, "active.bank-a=k2\nkey.bank-a.k1=" + b64("a1") + "\nkey.bank-a.k2=" + b64("a2") + "\n");
        Files.setLastModifiedTime(f, FileTime.from(Instant.parse("2026-12-02T00:00:00Z")));
        assertEquals("k2", keys.active("bank-a").orElseThrow().kid());
        assertTrue(keys.find("bank-a", "k1").isPresent());
    }

    @Test
    void aMissingFileHoldsNoKeysAndABrokenUpdateKeepsTheLastGoodCopy(@TempDir Path dir) throws Exception {
        assertTrue(new FileCreditorKeys(dir.resolve("absent")).active("bank-a").isEmpty());
        Path f = dir.resolve("keys.properties");
        Files.writeString(f, "active.bank-a=k1\nkey.bank-a.k1=" + b64("a1") + "\n");
        Files.setLastModifiedTime(f, FileTime.from(Instant.parse("2026-12-01T00:00:00Z")));
        var keys = new FileCreditorKeys(f);
        assertTrue(keys.active("bank-a").isPresent());
        Files.writeString(f, "key.bank-a.k1=not base64 !!\n");
        Files.setLastModifiedTime(f, FileTime.from(Instant.parse("2026-12-02T00:00:00Z")));
        assertTrue(keys.active("bank-a").isPresent(), "the mount was half written: keep what worked");
    }

    @Test
    void aShortKeyIsRefusedAndTheSecretDoesNotPrint() {
        try {
            new Key("k1", new byte[8]);
            assertFalse(true, "a short key must not be accepted");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("32 bytes"));
        }
        assertEquals("Key[kid=k1]", new Key("k1", new byte[32]).toString());
    }
}
