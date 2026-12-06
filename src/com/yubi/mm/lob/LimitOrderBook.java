package com.yubi.mm.lob;

import com.yubi.mm.core.Long2IntOpenHashMap;
import com.yubi.mm.core.Side;
import java.util.Arrays;

/**
 * Deterministic L3 Price-Time Priority (FIFO) Limit Order Book & Matching Engine.
 *
 * Complexity Guarantees:
 * - Best Bid / Best Ask lookup: O(1)
 * - Add Resting Limit Order:    O(1)
 * - Cancel Order by ID:         O(1) via Fibonacci-hashed Long2IntOpenHashMap + intrusive doubly-linked list
 * - Heap Allocations per op:    0 bytes
 *
 * Built-in Exchange Safety Invariants:
 * 1. Never Crossed Book: bestBidTicks < bestAskTicks strictly maintained after every event.
 * 2. Strict Price-Time FIFO within each tick level.
 * 3. Self-Trade Prevention (STP_CANCEL_RESTING): Prevents wash trades if a participant crosses own order.
 * 4. Post-Only Protection: Rejects passive maker quotes that would cross opposing liquidity.
 * 5. Liquidity Age Tracking: Enables O(1) detection of ephemeral spoof walls at top of book.
 */
public final class LimitOrderBook {

    public static final long EMPTY_BID_TICKS = Long.MIN_VALUE;
    public static final long EMPTY_ASK_TICKS = Long.MAX_VALUE;
    private static final int NONE_IDX = -1;

    private final long minPriceTicks;
    private final long maxPriceTicks;
    private final int levelCount;

    // Separate Bid and Ask ladders for strict structural separation
    private final int[] bidHeadSlot;
    private final int[] bidTailSlot;
    private final long[] bidLevelLots;
    private final int[] bidOrderCount;

    private final int[] askHeadSlot;
    private final int[] askTailSlot;
    private final long[] askLevelLots;
    private final int[] askOrderCount;

    private int bestBidIdx = NONE_IDX;
    private int bestAskIdx = NONE_IDX;

    private final OrderSlotPool pool;
    private final Long2IntOpenHashMap orderIndex;

    public LimitOrderBook(long minPriceTicks, long maxPriceTicks, int maxActiveOrdersPowerOfTwo) {
        if (minPriceTicks <= 0 || maxPriceTicks <= minPriceTicks) {
            throw new IllegalArgumentException("Invalid tick bounds: [" + minPriceTicks + ", " + maxPriceTicks + "]");
        }
        long span = maxPriceTicks - minPriceTicks + 1L;
        if (span > 250_000L) {
            throw new IllegalArgumentException("Tick ladder span too large for dense array: " + span);
        }
        this.minPriceTicks = minPriceTicks;
        this.maxPriceTicks = maxPriceTicks;
        this.levelCount = (int) span;

        this.bidHeadSlot = new int[levelCount];
        this.bidTailSlot = new int[levelCount];
        this.bidLevelLots = new long[levelCount];
        this.bidOrderCount = new int[levelCount];

        this.askHeadSlot = new int[levelCount];
        this.askTailSlot = new int[levelCount];
        this.askLevelLots = new long[levelCount];
        this.askOrderCount = new int[levelCount];

        this.pool = new OrderSlotPool(maxActiveOrdersPowerOfTwo);
        // Hash map sized 2x pool capacity so load factor never exceeds 50%
        this.orderIndex = new Long2IntOpenHashMap(maxActiveOrdersPowerOfTwo << 1);
        reset();
    }

    public void reset() {
        Arrays.fill(bidHeadSlot, OrderSlotPool.NULL_SLOT);
        Arrays.fill(bidTailSlot, OrderSlotPool.NULL_SLOT);
        Arrays.fill(bidLevelLots, 0L);
        Arrays.fill(bidOrderCount, 0);

        Arrays.fill(askHeadSlot, OrderSlotPool.NULL_SLOT);
        Arrays.fill(askTailSlot, OrderSlotPool.NULL_SLOT);
        Arrays.fill(askLevelLots, 0L);
        Arrays.fill(askOrderCount, 0);

        bestBidIdx = NONE_IDX;
        bestAskIdx = NONE_IDX;
        pool.reset();
        orderIndex.clear();
    }

    private int tickToIndex(long priceTicks) {
        return (int) (priceTicks - minPriceTicks);
    }

    private long indexToTick(int idx) {
        return minPriceTicks + idx;
    }

    /**
     * Submits a Limit Order (passive or marketable). If postOnly is true, rejects if it would cross.
     */
    public boolean submitLimitOrder(
            long orderId,
            int participantId,
            Side side,
            long priceTicks,
            long qtyLots,
            boolean postOnly,
            long timestampNs,
            ExecutionListener listener) {

        if (priceTicks < minPriceTicks || priceTicks > maxPriceTicks) {
            listener.onOrderRejected(orderId, participantId, side, priceTicks, qtyLots,
                    ExecutionListener.RejectReason.PRICE_OUT_OF_BOUNDS, timestampNs);
            return false;
        }
        if (qtyLots <= 0 || orderId == 0L) {
            listener.onOrderRejected(orderId, participantId, side, priceTicks, qtyLots,
                    ExecutionListener.RejectReason.INVALID_QUANTITY, timestampNs);
            return false;
        }
        if (orderIndex.get(orderId) != Long2IntOpenHashMap.MISSING_VALUE) {
            listener.onOrderRejected(orderId, participantId, side, priceTicks, qtyLots,
                    ExecutionListener.RejectReason.DUPLICATE_ORDER_ID, timestampNs);
            return false;
        }

        int targetIdx = tickToIndex(priceTicks);

        // Post-Only Check: Never cross opposing side
        if (postOnly) {
            if (side == Side.BUY && bestAskIdx != NONE_IDX && targetIdx >= bestAskIdx) {
                listener.onOrderRejected(orderId, participantId, side, priceTicks, qtyLots,
                        ExecutionListener.RejectReason.POST_ONLY_WOULD_CROSS, timestampNs);
                return false;
            }
            if (side == Side.SELL && bestBidIdx != NONE_IDX && targetIdx <= bestBidIdx) {
                listener.onOrderRejected(orderId, participantId, side, priceTicks, qtyLots,
                        ExecutionListener.RejectReason.POST_ONLY_WOULD_CROSS, timestampNs);
                return false;
            }
        }

        // Match aggressively against opposing book while price crosses
        long remainingLots = matchIncoming(orderId, participantId, side, targetIdx, qtyLots, timestampNs, listener);

        // Rest remaining unfilled quantity on the book
        if (remainingLots > 0) {
            int slot = pool.allocate(orderId, participantId, side, priceTicks, remainingLots, timestampNs);
            if (slot == OrderSlotPool.NULL_SLOT) {
                listener.onOrderRejected(orderId, participantId, side, priceTicks, remainingLots,
                        ExecutionListener.RejectReason.SLAB_POOL_EXHAUSTED, timestampNs);
                return false;
            }
            if (!orderIndex.put(orderId, slot)) {
                pool.release(slot);
                listener.onOrderRejected(orderId, participantId, side, priceTicks, remainingLots,
                        ExecutionListener.RejectReason.SLAB_POOL_EXHAUSTED, timestampNs);
                return false;
            }
            enqueueRestingSlot(slot, side, targetIdx, remainingLots);
            listener.onOrderAccepted(orderId, participantId, side, priceTicks, remainingLots, timestampNs);
        }
        return true;
    }

    /**
     * Submits an aggressive Market Sweep order (IOC - Immediate-Or-Cancel across available liquidity).
     */
    public long submitMarketSweep(
            long orderId,
            int participantId,
            Side side,
            long qtyLots,
            long timestampNs,
            ExecutionListener listener) {
        if (qtyLots <= 0) {
            return 0L;
        }
        int limitIdx = (side == Side.BUY) ? (levelCount - 1) : 0;
        long remaining = matchIncoming(orderId, participantId, side, limitIdx, qtyLots, timestampNs, listener);
        return qtyLots - remaining;
    }

    private long matchIncoming(
            long takerOrderId,
            int takerParticipantId,
            Side takerSide,
            int limitIdx,
            long initialQty,
            long timestampNs,
            ExecutionListener listener) {

        long remaining = initialQty;

        if (takerSide == Side.BUY) {
            while (remaining > 0 && bestAskIdx != NONE_IDX && bestAskIdx <= limitIdx) {
                int makerSlot = askHeadSlot[bestAskIdx];
                while (makerSlot != OrderSlotPool.NULL_SLOT && remaining > 0) {
                    int nextMaker = pool.nextSlot[makerSlot];
                    int makerParticipant = pool.participantIds[makerSlot];
                    long makerOrderId = pool.orderIds[makerSlot];
                    long makerPrice = pool.priceTicks[makerSlot];
                    long makerQty = pool.qtyLots[makerSlot];

                    // Self-Trade Prevention: cancel resting order of same participant
                    if (makerParticipant == takerParticipantId) {
                        unlinkAndReleaseSlot(makerSlot, Side.SELL, bestAskIdx);
                        listener.onOrderCanceled(makerOrderId, makerParticipant, Side.SELL, makerPrice, makerQty, true, timestampNs);
                        makerSlot = nextMaker;
                        continue;
                    }

                    long fillQty = Math.min(remaining, makerQty);
                    remaining -= fillQty;
                    long leftOnMaker = makerQty - fillQty;

                    if (leftOnMaker == 0L) {
                        unlinkAndReleaseSlot(makerSlot, Side.SELL, bestAskIdx);
                    } else {
                        pool.qtyLots[makerSlot] = leftOnMaker;
                        askLevelLots[bestAskIdx] -= fillQty;
                    }

                    listener.onTrade(
                            makerOrderId,
                            makerParticipant,
                            takerOrderId,
                            takerParticipantId,
                            Side.BUY,
                            makerPrice,
                            fillQty,
                            timestampNs);

                    makerSlot = nextMaker;
                }
                advanceBestAskIfNeeded();
            }
        } else {
            while (remaining > 0 && bestBidIdx != NONE_IDX && bestBidIdx >= limitIdx) {
                int makerSlot = bidHeadSlot[bestBidIdx];
                while (makerSlot != OrderSlotPool.NULL_SLOT && remaining > 0) {
                    int nextMaker = pool.nextSlot[makerSlot];
                    int makerParticipant = pool.participantIds[makerSlot];
                    long makerOrderId = pool.orderIds[makerSlot];
                    long makerPrice = pool.priceTicks[makerSlot];
                    long makerQty = pool.qtyLots[makerSlot];

                    if (makerParticipant == takerParticipantId) {
                        unlinkAndReleaseSlot(makerSlot, Side.BUY, bestBidIdx);
                        listener.onOrderCanceled(makerOrderId, makerParticipant, Side.BUY, makerPrice, makerQty, true, timestampNs);
                        makerSlot = nextMaker;
                        continue;
                    }

                    long fillQty = Math.min(remaining, makerQty);
                    remaining -= fillQty;
                    long leftOnMaker = makerQty - fillQty;

                    if (leftOnMaker == 0L) {
                        unlinkAndReleaseSlot(makerSlot, Side.BUY, bestBidIdx);
                    } else {
                        pool.qtyLots[makerSlot] = leftOnMaker;
                        bidLevelLots[bestBidIdx] -= fillQty;
                    }

                    listener.onTrade(
                            makerOrderId,
                            makerParticipant,
                            takerOrderId,
                            takerParticipantId,
                            Side.SELL,
                            makerPrice,
                            fillQty,
                            timestampNs);

                    makerSlot = nextMaker;
                }
                advanceBestBidIfNeeded();
            }
        }
        return remaining;
    }

    /**
     * Cancels an active resting order in O(1) time.
     */
    public boolean cancelOrder(long orderId, long timestampNs, ExecutionListener listener) {
        int slot = orderIndex.get(orderId);
        if (slot == Long2IntOpenHashMap.MISSING_VALUE) {
            return false;
        }
        Side side = pool.side(slot);
        long price = pool.priceTicks[slot];
        long qty = pool.qtyLots[slot];
        int participant = pool.participantIds[slot];
        int idx = tickToIndex(price);

        unlinkAndReleaseSlot(slot, side, idx);
        if (side == Side.BUY && idx == bestBidIdx) {
            advanceBestBidIfNeeded();
        } else if (side == Side.SELL && idx == bestAskIdx) {
            advanceBestAskIfNeeded();
        }
        listener.onOrderCanceled(orderId, participant, side, price, qty, false, timestampNs);
        return true;
    }

    /**
     * Synchronizes an external venue TRADE execution against a resting order in O(1) time
     * (used by live shadow-book adapters when fill notifications arrive separately from order submissions).
     */
    public boolean reduceRestingOrderOnExternalFill(long makerOrderId, long executedLots) {
        if (makerOrderId == 0L || executedLots <= 0L) {
            return false;
        }
        int slot = orderIndex.get(makerOrderId);
        if (slot == Long2IntOpenHashMap.MISSING_VALUE) {
            return false;
        }
        Side side = pool.side(slot);
        long price = pool.priceTicks[slot];
        long currentQty = pool.qtyLots[slot];
        int idx = tickToIndex(price);

        if (executedLots >= currentQty) {
            unlinkAndReleaseSlot(slot, side, idx);
            if (side == Side.BUY && idx == bestBidIdx) {
                advanceBestBidIfNeeded();
            } else if (side == Side.SELL && idx == bestAskIdx) {
                advanceBestAskIfNeeded();
            }
        } else {
            pool.qtyLots[slot] = currentQty - executedLots;
            if (side == Side.BUY) {
                bidLevelLots[idx] -= executedLots;
            } else {
                askLevelLots[idx] -= executedLots;
            }
        }
        return true;
    }

    private void enqueueRestingSlot(int slot, Side side, int idx, long qty) {
        if (side == Side.BUY) {
            int tail = bidTailSlot[idx];
            if (tail == OrderSlotPool.NULL_SLOT) {
                bidHeadSlot[idx] = slot;
                bidTailSlot[idx] = slot;
            } else {
                pool.nextSlot[tail] = slot;
                pool.prevSlot[slot] = tail;
                bidTailSlot[idx] = slot;
            }
            bidLevelLots[idx] = Math.addExact(bidLevelLots[idx], qty);
            bidOrderCount[idx]++;
            if (bestBidIdx == NONE_IDX || idx > bestBidIdx) {
                bestBidIdx = idx;
            }
        } else {
            int tail = askTailSlot[idx];
            if (tail == OrderSlotPool.NULL_SLOT) {
                askHeadSlot[idx] = slot;
                askTailSlot[idx] = slot;
            } else {
                pool.nextSlot[tail] = slot;
                pool.prevSlot[slot] = tail;
                askTailSlot[idx] = slot;
            }
            askLevelLots[idx] = Math.addExact(askLevelLots[idx], qty);
            askOrderCount[idx]++;
            if (bestAskIdx == NONE_IDX || idx < bestAskIdx) {
                bestAskIdx = idx;
            }
        }
    }

    private void unlinkAndReleaseSlot(int slot, Side side, int idx) {
        int prev = pool.prevSlot[slot];
        int next = pool.nextSlot[slot];
        long qty = pool.qtyLots[slot];
        long orderId = pool.orderIds[slot];

        if (side == Side.BUY) {
            if (prev == OrderSlotPool.NULL_SLOT) {
                bidHeadSlot[idx] = next;
            } else {
                pool.nextSlot[prev] = next;
            }
            if (next == OrderSlotPool.NULL_SLOT) {
                bidTailSlot[idx] = prev;
            } else {
                pool.prevSlot[next] = prev;
            }
            bidLevelLots[idx] -= qty;
            bidOrderCount[idx]--;
        } else {
            if (prev == OrderSlotPool.NULL_SLOT) {
                askHeadSlot[idx] = next;
            } else {
                pool.nextSlot[prev] = next;
            }
            if (next == OrderSlotPool.NULL_SLOT) {
                askTailSlot[idx] = prev;
            } else {
                pool.prevSlot[next] = prev;
            }
            askLevelLots[idx] -= qty;
            askOrderCount[idx]--;
        }

        orderIndex.remove(orderId);
        pool.release(slot);
    }

    private void advanceBestBidIfNeeded() {
        while (bestBidIdx != NONE_IDX && bidLevelLots[bestBidIdx] <= 0L) {
            bestBidIdx--;
        }
    }

    private void advanceBestAskIfNeeded() {
        while (bestAskIdx != NONE_IDX && bestAskIdx < levelCount && askLevelLots[bestAskIdx] <= 0L) {
            bestAskIdx++;
        }
        if (bestAskIdx >= levelCount) {
            bestAskIdx = NONE_IDX;
        }
    }

    public boolean hasBothSides() {
        return bestBidIdx != NONE_IDX && bestAskIdx != NONE_IDX;
    }

    public long bestBidTicks() {
        return bestBidIdx == NONE_IDX ? EMPTY_BID_TICKS : indexToTick(bestBidIdx);
    }

    public long bestAskTicks() {
        return bestAskIdx == NONE_IDX ? EMPTY_ASK_TICKS : indexToTick(bestAskIdx);
    }

    public long bestBidLots() {
        return bestBidIdx == NONE_IDX ? 0L : bidLevelLots[bestBidIdx];
    }

    public long bestAskLots() {
        return bestAskIdx == NONE_IDX ? 0L : askLevelLots[bestAskIdx];
    }

    public long spreadTicks() {
        if (!hasBothSides()) {
            return 0L;
        }
        return bestAskTicks() - bestBidTicks();
    }

    public long midTicksX2() {
        if (!hasBothSides()) {
            return 0L;
        }
        return bestBidTicks() + bestAskTicks();
    }

    /**
     * Computes top-K depth volume on the given side without heap allocations.
     */
    public long topKLots(Side side, int kLevels) {
        long sum = 0L;
        int found = 0;
        if (side == Side.BUY) {
            for (int idx = bestBidIdx; idx != NONE_IDX && found < kLevels; idx--) {
                if (bidLevelLots[idx] > 0) {
                    sum += bidLevelLots[idx];
                    found++;
                }
            }
        } else {
            for (int idx = bestAskIdx; idx != NONE_IDX && idx < levelCount && found < kLevels; idx++) {
                if (askLevelLots[idx] > 0) {
                    sum += askLevelLots[idx];
                    found++;
                }
            }
        }
        return sum;
    }

    /**
     * Populates top-K L2 price/qty arrays for zero-allocation UI snapshot & multi-level OFI.
     * Returns actual number of levels populated.
     */
    public int copyTopLevels(Side side, int maxLevels, long[] outPriceTicks, long[] outLots) {
        int count = 0;
        if (side == Side.BUY) {
            for (int idx = bestBidIdx; idx != NONE_IDX && count < maxLevels; idx--) {
                if (bidLevelLots[idx] > 0) {
                    outPriceTicks[count] = indexToTick(idx);
                    outLots[count] = bidLevelLots[idx];
                    count++;
                }
            }
        } else {
            for (int idx = bestAskIdx; idx != NONE_IDX && idx < levelCount && count < maxLevels; idx++) {
                if (askLevelLots[idx] > 0) {
                    outPriceTicks[count] = indexToTick(idx);
                    outLots[count] = askLevelLots[idx];
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * Anti-Spoofing Microstructure Sensor Support:
     * Computes volume-weighted average order age (in nanoseconds) at the best level on `side`,
     * excluding orders belonging to `excludeParticipantId` (our own quotes).
     *
     * Genuine liquidity rests for tens/hundreds of milliseconds; ephemeral spoof walls have age ~ 0!
     */
    public double bestLevelWeightedAgeNs(Side side, long nowNs, int excludeParticipantId) {
        int idx = (side == Side.BUY) ? bestBidIdx : bestAskIdx;
        if (idx == NONE_IDX) {
            return 0.0;
        }
        int slot = (side == Side.BUY) ? bidHeadSlot[idx] : askHeadSlot[idx];
        long weightedAgeSum = 0L;
        long totalExternalLots = 0L;
        while (slot != OrderSlotPool.NULL_SLOT) {
            if (pool.participantIds[slot] != excludeParticipantId) {
                long qty = pool.qtyLots[slot];
                long age = Math.max(0L, nowNs - pool.createdAtNs[slot]);
                weightedAgeSum += age * qty;
                totalExternalLots += qty;
            }
            slot = pool.nextSlot[slot];
        }
        return totalExternalLots == 0L ? 0.0 : (double) weightedAgeSum / totalExternalLots;
    }

    /**
     * Structural Invariant Verifier used in unit & property-based fuzz testing:
     * 1. Never crossed (bestBid < bestAsk when both exist)
     * 2. Level sums exactly match linked-list traversal sums
     * 3. Active pool count == hash-map size
     */
    public boolean verifyBookInvariants() {
        if (hasBothSides() && bestBidIdx >= bestAskIdx) {
            return false;
        }
        int countedOrders = 0;
        for (int i = 0; i < levelCount; i++) {
            if (bidLevelLots[i] < 0 || askLevelLots[i] < 0) {
                return false;
            }
            long bSum = 0L;
            int s = bidHeadSlot[i];
            while (s != OrderSlotPool.NULL_SLOT) {
                bSum += pool.qtyLots[s];
                countedOrders++;
                s = pool.nextSlot[s];
            }
            if (bSum != bidLevelLots[i]) {
                return false;
            }

            long aSum = 0L;
            s = askHeadSlot[i];
            while (s != OrderSlotPool.NULL_SLOT) {
                aSum += pool.qtyLots[s];
                countedOrders++;
                s = pool.nextSlot[s];
            }
            if (aSum != askLevelLots[i]) {
                return false;
            }
        }
        return countedOrders == pool.activeCount() && countedOrders == orderIndex.size();
    }

    public int activeOrderCount() {
        return pool.activeCount();
    }

    public long minPriceTicks() {
        return minPriceTicks;
    }

    public long maxPriceTicks() {
        return maxPriceTicks;
    }
}
