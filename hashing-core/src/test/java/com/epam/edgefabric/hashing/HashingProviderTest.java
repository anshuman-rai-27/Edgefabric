package com.epam.edgefabric.hashing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("HashingProvider Tests")
class HashingProviderTest {



    @Test
    @DisplayName("Should return Message Digest Hashing instance for SHA-256")
    void mdReturnsMessageDigestHashingInstance() {
        Hashing hashing = HashingProvider.getInstance(HashingAlgorithm.SHA256);

        assertNotNull(hashing,
                "Expected non-null instance for SHA-256");
        assertInstanceOf(MessageDigestHashing.class, hashing,
                "Expected MurmurHashing instance for SHA-256");
    }

    @Test
    @DisplayName("Should return same instance on multiple calls")
    void sameAlgorithmReturnsSameInstance() {
        Hashing firstInstance = HashingProvider.getInstance(HashingAlgorithm.MURMUR3);
        Hashing secondInstance = HashingProvider.getInstance(HashingAlgorithm.MURMUR3);

        assertSame(firstInstance, secondInstance,
                "Expected same instance on multiple calls");
    }
}