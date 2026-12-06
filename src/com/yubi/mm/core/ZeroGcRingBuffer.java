package com.yubi.mm.core;

/**
 * LMAX Disruptor-inspired Zero-Allocation Pre-Allocated RingBuffer.
 *
 * Mechanical Sympathy Features:
 * 1. Power-of-two capacity enables bitwise mask indexing (seq & indexMask) instead of slow % modulo.
 * 2. Pre-faults all MarketEvent Flyweight instances at startup (zero GC during trading).
 * 3. Cache-line padding around head/tail sequence cursors prevents false sharing across 64-byte CPU L1 lines.
 */
abstract class RingBufferPad0 {
    protected long p1, p2, p3, p4, p5, p6, p7;
}

abstract class RingBufferProducerFields extends RingBufferPad0 {
    protected volatile long writeCursor = 0L;
}

abstract class RingBufferPad1 extends RingBufferProducerFields {
    protected long p8, p9, p10, p11, p12, p13, p14;
}

abstract class RingBufferConsumerFields extends RingBufferPad1 {
    protected volatile long readCursor = 0L;
}

public final class ZeroGcRingBuffer extends RingBufferConsumerFields {
    protected long p15, p16, p17, p18, p19, p20, p21;

    private final int capacity;
    private final int indexMask;
    private final MarketEvent[] entries;

    public ZeroGcRingBuffer(int capacityPowerOfTwo) {
        if (capacityPowerOfTwo <= 0 || Integer.bitCount(capacityPowerOfTwo) != 1) {
            throw new IllegalArgumentException("Capacity must be a positive power of two, got: " + capacityPowerOfTwo);
        }
        this.capacity = capacityPowerOfTwo;
        this.indexMask = capacityPowerOfTwo - 1;
        this.entries = new MarketEvent[capacityPowerOfTwo];
        for (int i = 0; i < capacityPowerOfTwo; i++) {
            this.entries[i] = new MarketEvent();
        }
    }

    /**
     * Claims the next mutable Flyweight slot for publishing, returning null if buffer is full (backpressure).
     */
    public MarketEvent tryClaim() {
        final long currentWrite = writeCursor;
        if (currentWrite - readCursor >= capacity) {
            return null;
        }
        MarketEvent slot = entries[(int) (currentWrite & indexMask)];
        slot.reset();
        slot.sequenceId = currentWrite;
        return slot;
    }

    public void commit() {
        writeCursor = writeCursor + 1L;
    }

    /**
     * Polls next committed event in strict FIFO sequence order without allocating objects.
     */
    public MarketEvent poll() {
        final long currentRead = readCursor;
        if (currentRead >= writeCursor) {
            return null;
        }
        return entries[(int) (currentRead & indexMask)];
    }

    public void advance() {
        readCursor = readCursor + 1L;
    }

    public int pendingCount() {
        return (int) (writeCursor - readCursor);
    }

    public int capacity() {
        return capacity;
    }

    public void clear() {
        readCursor = 0L;
        writeCursor = 0L;
    }
}
