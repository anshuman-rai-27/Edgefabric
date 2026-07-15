package com.epam.edgefabric.hashing;

public class HashingProvider {

    private static Hashing instance;

    private HashingProvider() { }

    public static Hashing getInstance(HashingAlgorithm algorithm) {
        if (instance == null) {
            if (algorithm == HashingAlgorithm.MURMUR3) {
                instance = new MurmurHashing();
            } else {
                instance = new MessageDigestHashing(algorithm.getAlgorithmName());
            }
        }
        return instance;
    }
}