package com.epam.edgefabric.hashing;

import java.nio.charset.StandardCharsets;

/**
 * MurmurHash3 (32-bit) implementation.
 * Fast, non-cryptographic hash with excellent distribution.
 * Ideal for consistent hashing in distributed caching.
 *
 * <p>Algorithm constants (C1, C2, M, N, finalization multipliers) are
 * mathematically chosen by Austin Appleby (algorithm inventor) to
 * maximize bit mixing and minimize hash collisions.
 * These are NOT arbitrary — do not modify them.</p>
 *
 * @see <a href="https://github.com/aappleby/smhasher">SMHasher - Original MurmurHash</a>
 */
class MurmurHashing implements Hashing {

    /** Default seed — a prime number for initial hash state */
    private static final int DEFAULT_SEED = 104729;

    private static final int BODY_MULTIPLIER_1 = 0xcc9e2d51;
    private static final int BODY_MULTIPLIER_2 = 0x1b873593;
    private static final int BODY_ROTATION = 15;
    private static final int HASH_ROTATION = 13;
    private static final int HASH_MULTIPLIER = 5;
    private static final int HASH_ADDEND = 0xe6546b64;

    private static final int FINAL_MULTIPLIER_1 = 0x85ebca6b;
    private static final int FINAL_MULTIPLIER_2 = 0xc2b2ae35;
    private static final int FINAL_SHIFT_1 = 16;
    private static final int FINAL_SHIFT_2 = 13;

    private static final int BLOCK_SIZE = 4;

    private final int seed;

    MurmurHashing() {
        this(DEFAULT_SEED);
    }

    MurmurHashing(int seed) {
        this.seed = seed;
    }

    @Override
    public int hash(String key) {
        if (key == null) {
            throw new IllegalArgumentException("Key must not be null");
        }

        byte[] data = key.getBytes(StandardCharsets.UTF_8);

        int hash = seed;
        hash = processBody(data, hash);
        hash = processTail(data, hash);
        return finalizeMix(hash, data.length);
    }

    /**
     * Processes complete 4-byte blocks.
     * Each block is mixed using multiply-rotate-XOR operations.
     */
    private int processBody(byte[] data, int hash) {
        int nblocks = data.length / BLOCK_SIZE;

        for (int i = 0; i < nblocks; i++) {
            int block = readBlock(data, i * BLOCK_SIZE);
            block = mixBlock(block);

            hash ^= block;
            hash = Integer.rotateLeft(hash, HASH_ROTATION);
            hash = hash * HASH_MULTIPLIER + HASH_ADDEND;
        }

        return hash;
    }

    /**
     * Handles remaining bytes that don't fill a complete 4-byte block.
     */
    private int processTail(byte[] data, int hash) {
        int tailStart = (data.length / BLOCK_SIZE) * BLOCK_SIZE;
        int remaining = data.length - tailStart;

        if (remaining == 0) {
            return hash;
        }

        int k = buildTailBlock(data, tailStart, remaining);
        hash ^= mixBlock(k);

        return hash;
    }

    /**
     * Final avalanche mixing — ensures small input changes
     * propagate to all output bits.
     */
    private int finalizeMix(int hash, int length) {
        hash ^= length;
        hash ^= (hash >>> FINAL_SHIFT_1);
        hash *= FINAL_MULTIPLIER_1;
        hash ^= (hash >>> FINAL_SHIFT_2);
        hash *= FINAL_MULTIPLIER_2;
        hash ^= (hash >>> FINAL_SHIFT_1);
        return hash;
    }

    /**
     * Applies multiply-rotate-multiply mixing to a single block.
     */
    private int mixBlock(int block) {
        block *= BODY_MULTIPLIER_1;
        block = Integer.rotateLeft(block, BODY_ROTATION);
        block *= BODY_MULTIPLIER_2;
        return block;
    }

    /**
     * Reads 4 bytes from data at the given index as a little-endian int.
     */
    private int readBlock(byte[] data, int index) {
        return (data[index] & 0xFF)
                | ((data[index + 1] & 0xFF) << 8)
                | ((data[index + 2] & 0xFF) << 16)
                | ((data[index + 3] & 0xFF) << 24);
    }

    /**
     * Builds a partial block from remaining tail bytes (1-3 bytes).
     */
    private int buildTailBlock(byte[] data, int tailStart, int remaining) {
        int k = 0;
        for (int i = remaining - 1; i >= 0; i--) {
            k <<= 8;
            k |= (data[tailStart + i] & 0xFF);
        }
        return k;
    }
}