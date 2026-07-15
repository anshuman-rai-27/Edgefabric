package com.epam.edgefabric.hashing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("MessageDigestHashing Tests")
class MessageDigestHashingTest {

    @Test
    @DisplayName("Should return consistent hash for same key using MD5")
    void md5SameKeyReturnsConsistentHash() {
        Hashing hashing = new MessageDigestHashing("MD5");

        int firstHash = hashing.hash("test-key");
        int secondHash = hashing.hash("test-key");

        assertEquals(firstHash, secondHash,
                "Expected same hash for same key using MD5");
    }

    @Test
    @DisplayName("Should throw IllegalArgumentException when null key is passed")
    void nullKeyThrowsIllegalArgumentException() {
        Hashing hashing = new MessageDigestHashing("MD5");

        assertThrows(
                IllegalArgumentException.class,
                () -> hashing.hash(null),
                "Expected IllegalArgumentException when null key is passed"
        );
    }

    @Test
    @DisplayName("Should throw IllegalArgumentException for invalid algorithm")
    void invalidAlgorithmThrowsIllegalArgumentException() {
        assertThrows(
                IllegalArgumentException.class,
                () -> new MessageDigestHashing("INVALID"),
                "Expected IllegalArgumentException for unsupported algorithm"
        );
    }
}