package com.yubi.mm.core;

import java.util.Arrays;

/**
 * Zero-Allocation Open-Addressed Primitive Hash Map (long orderId -> int slotIndex).
 *
 * Why not java.util.HashMap<Long, Integer>?
 * 1. Autoboxing Long.valueOf() allocates heap objects once outside [-128, 127], causing GC pauses.
 * 2. Pointer-chasing Node<K,V> wrappers triggers L1/L2 CPU cache misses.
 *
 * Why Backward-Shift Deletion instead of Tombstones?
 * Market makers cancel >95% of resting orders. Naive open-addressed maps leave "DELETED" tombstones,
 * degrading O(1) probe chains toward O(N) over millions of cancel/replace cycles!
 * Backward-shift deletion restores probe invariants immediately with zero tombstones and zero rehashing.
 */
public final class Long2IntOpenHashMap {

    public static final int MISSING_VALUE = -1;
    private static final long EMPTY_KEY = 0L;
    private static final long FIBONACCI_MIX = 0x9E3779B97F4A7C15L;

    private final int capacity;
    private final int mask;
    private final int maxLoad;
    private final long[] keys;
    private final int[] values;
    private int size;

    public Long2IntOpenHashMap(int capacityPowerOfTwo) {
        if (capacityPowerOfTwo < 16 || Integer.bitCount(capacityPowerOfTwo) != 1) {
            throw new IllegalArgumentException("Capacity must be power of two >= 16: " + capacityPowerOfTwo);
        }
        this.capacity = capacityPowerOfTwo;
        this.mask = capacityPowerOfTwo - 1;
        this.maxLoad = (capacityPowerOfTwo * 3) >>> 2; // 75% max load factor
        this.keys = new long[capacityPowerOfTwo];
        this.values = new int[capacityPowerOfTwo];
        Arrays.fill(this.values, MISSING_VALUE);
    }

    private int hashIndex(long key) {
        long h = key * FIBONACCI_MIX;
        h ^= (h >>> 32);
        return (int) h & mask;
    }

    public int get(long key) {
        if (key == EMPTY_KEY) {
            return MISSING_VALUE;
        }
        int idx = hashIndex(key);
        while (true) {
            long k = keys[idx];
            if (k == EMPTY_KEY) {
                return MISSING_VALUE;
            }
            if (k == key) {
                return values[idx];
            }
            idx = (idx + 1) & mask;
        }
    }

    public boolean put(long key, int value) {
        if (key == EMPTY_KEY || value < 0) {
            throw new IllegalArgumentException("Invalid key=" + key + " or value=" + value);
        }
        int idx = hashIndex(key);
        while (true) {
            long k = keys[idx];
            if (k == EMPTY_KEY) {
                if (size >= maxLoad) {
                    return false; // Pre-allocated slab full; caller handles reject deterministically
                }
                keys[idx] = key;
                values[idx] = value;
                size++;
                return true;
            }
            if (k == key) {
                values[idx] = value;
                return true;
            }
            idx = (idx + 1) & mask;
        }
    }

    /**
     * Removes key in O(1) expected time using Knuth Algorithm R (backward-shift deletion),
     * leaving ZERO tombstones so millions of cancel/replace cycles never degrade lookup latency.
     */
    public int remove(long key) {
        if (key == EMPTY_KEY) {
            return MISSING_VALUE;
        }
        int idx = hashIndex(key);
        while (true) {
            long k = keys[idx];
            if (k == EMPTY_KEY) {
                return MISSING_VALUE;
            }
            if (k == key) {
                int removedVal = values[idx];
                shiftRemove(idx);
                size--;
                return removedVal;
            }
            idx = (idx + 1) & mask;
        }
    }

    private void shiftRemove(int holeIdx) {
        int curr = holeIdx;
        int next = (curr + 1) & mask;
        while (keys[next] != EMPTY_KEY) {
            int natural = hashIndex(keys[next]);
            // Cyclic interval check: should keys[next] move back into 'curr'?
            boolean shouldMove = (curr <= next)
                    ? (natural <= curr || natural > next)
                    : (natural <= curr && natural > next);
            if (shouldMove) {
                keys[curr] = keys[next];
                values[curr] = values[next];
                curr = next;
            }
            next = (next + 1) & mask;
        }
        keys[curr] = EMPTY_KEY;
        values[curr] = MISSING_VALUE;
    }

    public int size() {
        return size;
    }

    public void clear() {
        Arrays.fill(keys, EMPTY_KEY);
        Arrays.fill(values, MISSING_VALUE);
        size = 0;
    }
}
