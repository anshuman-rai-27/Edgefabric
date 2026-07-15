package com.epam.edgefabric.hashing;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

class MessageDigestHashing implements Hashing {

    private final MessageDigest md;

    public MessageDigestHashing(String algorithm) {
        try {
            this.md = MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalArgumentException("Unsupported algorithm: " + algorithm, e);
        }
    }

    @Override
    public int hash(String key) {
        if (key == null) {
            throw new IllegalArgumentException("Key must not be null");
        }
        byte[] digest = md.digest(key.getBytes(StandardCharsets.UTF_8));
        return ((digest[3] & 0xFF) << 24)
                | ((digest[2] & 0xFF) << 16)
                | ((digest[1] & 0xFF) << 8)
                | (digest[0] & 0xFF);
    }
}