package com.acme.insurance.claims.security;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Base64;
import org.junit.jupiter.api.Test;

class PiiEncryptionTest {
    @Test
    void encryptsSameValueWithDifferentNonces() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        PiiEncryption encryption = new PiiEncryption(key);

        byte[] first = encryption.encrypt("claimant@example.com");
        byte[] second = encryption.encrypt("claimant@example.com");

        assertNotEquals(Base64.getEncoder().encodeToString(first),
                Base64.getEncoder().encodeToString(second));
        assertTrue(first.length > 12);
    }

    @Test
    void rejectsInvalidKeyLength() {
        String shortKey = Base64.getEncoder().encodeToString(new byte[16]);

        assertThrows(IllegalStateException.class, () -> new PiiEncryption(shortKey));
    }
}
