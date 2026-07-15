package com.epam.edgefabric.hashing;

public enum HashingAlgorithm {

    MD5("MD5"),
    SHA1("SHA-1"),
    SHA256("SHA-256"),
    MURMUR3("MURMUR3");

    private final String algorithmName;

    HashingAlgorithm(String algorithmName) {
        this.algorithmName = algorithmName;
    }

    public String getAlgorithmName() {
        return algorithmName;
    }
}