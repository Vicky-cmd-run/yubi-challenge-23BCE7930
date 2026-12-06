package com.yubi.mm.lob;

import com.yubi.mm.core.Side;
import java.util.Arrays;

/**
 * Structure-of-Arrays (SoA) Pre-Allocated Intrusive Order Slab Pool.
 *
 * Mechanical Sympathy Rationale:
 * Instead of allocating `Order` objects on the Java heap (which incurs 16-byte object headers,
 * GC card-table scanning, and pointer chasing), all active resting orders reside in contiguous
 * primitive arrays indexed by an integer `slot` in [0, capacity - 1], managed by an O(1)
 * intrusive freelist (`freeHead`).
 */
public final class OrderSlotPool {

    public static final int NULL_SLOT = -1;

    private final int capacity;
    public final long[] orderIds;
    public final int[] participantIds;
    public final byte[] sideCodes; // +1 = BUY, -1 = SELL
    public final long[] priceTicks;
    public final long[] qtyLots;
    public final long[] createdAtNs;
    public final int[] prevSlot;
    public final int[] nextSlot;
    private final boolean[] active;

    private int freeHead;
    private int activeCount;

    public OrderSlotPool(int capacity) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("Capacity must be > 0: " + capacity);
        }
        this.capacity = capacity;
        this.orderIds = new long[capacity];
        this.participantIds = new int[capacity];
        this.sideCodes = new byte[capacity];
        this.priceTicks = new long[capacity];
        this.qtyLots = new long[capacity];
        this.createdAtNs = new long[capacity];
        this.prevSlot = new int[capacity];
        this.nextSlot = new int[capacity];
        this.active = new boolean[capacity];
        reset();
    }

    public void reset() {
        Arrays.fill(active, false);
        Arrays.fill(prevSlot, NULL_SLOT);
        for (int i = 0; i < capacity - 1; i++) {
            nextSlot[i] = i + 1;
        }
        nextSlot[capacity - 1] = NULL_SLOT;
        freeHead = 0;
        activeCount = 0;
    }

    public int allocate(
            long orderId,
            int participantId,
            Side side,
            long priceTick,
            long qty,
            long timestampNs) {
        if (freeHead == NULL_SLOT) {
            return NULL_SLOT;
        }
        int slot = freeHead;
        freeHead = nextSlot[slot];

        orderIds[slot] = orderId;
        participantIds[slot] = participantId;
        sideCodes[slot] = (byte) side.sign();
        priceTicks[slot] = priceTick;
        qtyLots[slot] = qty;
        createdAtNs[slot] = timestampNs;
        prevSlot[slot] = NULL_SLOT;
        nextSlot[slot] = NULL_SLOT;
        active[slot] = true;
        activeCount++;
        return slot;
    }

    public void release(int slot) {
        if (slot < 0 || slot >= capacity || !active[slot]) {
            throw new IllegalStateException("Double-free or invalid slot release: " + slot);
        }
        active[slot] = false;
        orderIds[slot] = 0L;
        qtyLots[slot] = 0L;
        prevSlot[slot] = NULL_SLOT;
        nextSlot[slot] = freeHead;
        freeHead = slot;
        activeCount--;
    }

    public Side side(int slot) {
        return sideCodes[slot] > 0 ? Side.BUY : Side.SELL;
    }

    public boolean isActive(int slot) {
        return slot >= 0 && slot < capacity && active[slot];
    }

    public int activeCount() {
        return activeCount;
    }

    public int capacity() {
        return capacity;
    }
}
