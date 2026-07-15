package com.epam.edgefabric.hashing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("MurmurHashing Tests")
class MurmurHashingTest {

    private final Hashing murmurHashing = new MurmurHashing();

    @Test
    @DisplayName("Same key should always produce same hash")
    void sameKeyProducesConsistentHash() {
        int firstHash = murmurHashing.hash("test-key");
        int secondHash = murmurHashing.hash("test-key");

        assertEquals(firstHash, secondHash,
                "Expected same hash for same key on repeated calls");
    }

    @Test
    @DisplayName("Different keys should produce different hashes")
    void differentKeysProduceDifferentHashes() {
        int firstHash = murmurHashing.hash("key-1");
        int secondHash = murmurHashing.hash("key-2");

        assertNotEquals(firstHash, secondHash,
                "Expected different hashes for different keys");
    }

    @Test
    @DisplayName("Should throw IllegalArgumentException for null key")
    void nullKeyThrowsIllegalArgumentException() {
        assertThrows(
                IllegalArgumentException.class,
                () -> murmurHashing.hash(null),
                "Expected IllegalArgumentException when null key is passed"
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "a",
            "abcd",
            "abcdefgh",
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    })
    @DisplayName("Should produce consistent hash for various key lengths")
    void variousKeyLengthsReturnConsistentHash(String key) {
        int firstHash = murmurHashing.hash(key);
        int secondHash = murmurHashing.hash(key);

        assertEquals(firstHash, secondHash,
                "Expected consistent hash for key of length: " + key.length());
    }

    @Test
    @DisplayName("Custom seed should produce different hash than default seed")
    void customSeedProducesDifferentHash() {
        Hashing defaultSeedHashing = new MurmurHashing();
        Hashing customSeedHashing = new MurmurHashing(42);

        assertNotEquals(
                defaultSeedHashing.hash("test"),
                customSeedHashing.hash("test"),
                "Expected different hashes when different seeds are used"
        );
    }
}