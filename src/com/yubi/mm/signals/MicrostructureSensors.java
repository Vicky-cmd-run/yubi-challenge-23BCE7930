package com.yubi.mm.signals;

import com.yubi.mm.core.Side;
import com.yubi.mm.lob.LimitOrderBook;

/**
 * Zero-Allocation O(1) Incremental Microstructure Perception Layer.
 *
 * Extracts five orthogonal real-time signals from L3 book & trade events:
 * 1. Age-Discounted Multi-Level Microprice (neutralizes ephemeral spoof walls)
 * 2. EWMA Realized Volatility (in ticks)
 * 3. Cont-Kukanov-Stoikov Order Flow Imbalance (OFI, normalized in [-1, +1])
 * 4. Bivariate Hawkes Self-Exciting Trade Intensity (lambdaBuy, lambdaSell)
 * 5. Volume-Synchronized Probability of Informed Trading (VPIN in [0, 1])
 * 6. Rolling Short-Horizon Post-Fill Markout RingBuffer (feeds System 2 Bandit & Safety Shield)
 */
public final class MicrostructureSensors {

    private static final double AGE_MATURITY_NS = 25_000_000.0; // 25ms order maturity half-life scale
    private static final int VPIN_NUM_BUCKETS = 16;
    private static final int MARKOUT_QUEUE_CAPACITY = 256; // Power of two
    private static final int MARKOUT_MASK = MARKOUT_QUEUE_CAPACITY - 1;

    private final int selfParticipantId;
    private final long vpinBucketVolumeLots;
    private final long markoutHorizonNs;

    // Microprice & EWMA Volatility state
    private double ageDiscountedMicropriceTicks;
    private double prevMicropriceTicks;
    private double ewmaVarTicksSq = 4.0;
    private static final double VOL_ALPHA = 0.06;
    private static final double MIN_VOL_TICKS = 1.0;

    // Multi-level OFI state
    private long prevBestBidTicks = LimitOrderBook.EMPTY_BID_TICKS;
    private long prevBestAskTicks = LimitOrderBook.EMPTY_ASK_TICKS;
    private long prevBestBidLots = 0L;
    private long prevBestAskLots = 0L;
    private double ewmaOfi = 0.0;
    private double ewmaDepthLots = 50.0;

    // Bivariate Hawkes trade arrival intensity
    private static final double HAWKES_MU = 0.5;
    private static final double HAWKES_ALPHA = 1.35;
    private static final double HAWKES_BETA_PER_SEC = 8.0;
    private double lambdaBuy = HAWKES_MU;
    private double lambdaSell = HAWKES_MU;
    private long lastHawkesUpdateNs = 0L;

    // VPIN fixed-volume bucket ring buffer (zero heap allocations)
    private final double[] vpinImbalances = new double[VPIN_NUM_BUCKETS];
    private int vpinCursor = 0;
    private int vpinFilledCount = 0;
    private double vpinRollingSum = 0.0;
    private long currentBucketBuyLots = 0L;
    private long currentBucketSellLots = 0L;

    // Cancel-to-trade & Spoof suspicion metrics
    private double ewmaExternalCancelLots = 0.0;
    private double ewmaTradeLots = 10.0;
    private double spoofSuspicionScore = 0.0;

    // Pre-allocated Post-Fill Markout RingBuffer
    private final long[] pendingFillTsNs = new long[MARKOUT_QUEUE_CAPACITY];
    private final long[] pendingFillPriceTicks = new long[MARKOUT_QUEUE_CAPACITY];
    private final int[] pendingFillSideSign = new int[MARKOUT_QUEUE_CAPACITY];
    private final long[] pendingFillLots = new long[MARKOUT_QUEUE_CAPACITY];
    private final int[] pendingFillArmIdx = new int[MARKOUT_QUEUE_CAPACITY];
    private int markoutHead = 0;
    private int markoutTail = 0;

    private double ewmaMarkoutTicks = 0.0;
    private long resolvedMarkoutCount = 0L;

    public interface MarkoutCallback {
        void onMarkoutResolved(int banditArmIdx, double markoutTicks, long qtyLots);
    }

    public MicrostructureSensors(int selfParticipantId, long vpinBucketVolumeLots, long markoutHorizonNs) {
        this.selfParticipantId = selfParticipantId;
        this.vpinBucketVolumeLots = Math.max(10L, vpinBucketVolumeLots);
        this.markoutHorizonNs = Math.max(1_000_000L, markoutHorizonNs);
    }

    public void reset() {
        ageDiscountedMicropriceTicks = 0.0;
        prevMicropriceTicks = 0.0;
        ewmaVarTicksSq = 4.0;
        prevBestBidTicks = LimitOrderBook.EMPTY_BID_TICKS;
        prevBestAskTicks = LimitOrderBook.EMPTY_ASK_TICKS;
        prevBestBidLots = 0L;
        prevBestAskLots = 0L;
        ewmaOfi = 0.0;
        ewmaDepthLots = 50.0;
        lambdaBuy = HAWKES_MU;
        lambdaSell = HAWKES_MU;
        lastHawkesUpdateNs = 0L;
        vpinCursor = 0;
        vpinFilledCount = 0;
        vpinRollingSum = 0.0;
        currentBucketBuyLots = 0L;
        currentBucketSellLots = 0L;
        ewmaExternalCancelLots = 0.0;
        ewmaTradeLots = 10.0;
        spoofSuspicionScore = 0.0;
        markoutHead = 0;
        markoutTail = 0;
        ewmaMarkoutTicks = 0.0;
        resolvedMarkoutCount = 0L;
    }

    /**
     * Updates book-derived sensors in O(1) time on every book snapshot/tick.
     */
    public void onBookUpdate(LimitOrderBook book, long nowNs, MarkoutCallback markoutCallback) {
        decayHawkesTo(nowNs);

        if (!book.hasBothSides()) {
            return;
        }

        long bestBid = book.bestBidTicks();
        long bestAsk = book.bestAskTicks();
        long bidLots1 = book.bestBidLots();
        long askLots1 = book.bestAskLots();
        double midTicks = 0.5 * (bestBid + bestAsk);

        // 1. Age-Discounted Multi-Level Microprice (Neutralizes ephemeral spoof orders!)
        double bidAgeNs = book.bestLevelWeightedAgeNs(Side.BUY, nowNs, selfParticipantId);
        double askAgeNs = book.bestLevelWeightedAgeNs(Side.SELL, nowNs, selfParticipantId);

        double bidTrust = clamp(1.0 - Math.exp(-bidAgeNs / AGE_MATURITY_NS), 0.08, 1.0);
        double askTrust = clamp(1.0 - Math.exp(-askAgeNs / AGE_MATURITY_NS), 0.08, 1.0);

        long top3BidLots = book.topKLots(Side.BUY, 3);
        long top3AskLots = book.topKLots(Side.SELL, 3);

        double effBidVol = (0.7 * bidLots1 * bidTrust) + (0.3 * Math.max(0L, top3BidLots - bidLots1));
        double effAskVol = (0.7 * askLots1 * askTrust) + (0.3 * Math.max(0L, top3AskLots - askLots1));

        double denom = effBidVol + effAskVol;
        double rawMicro = (denom > 1e-6)
                ? (effBidVol * bestAsk + effAskVol * bestBid) / denom
                : midTicks;
        // Strict collar inside [bestBid, bestAsk]
        ageDiscountedMicropriceTicks = clamp(rawMicro, bestBid, bestAsk);

        // Detect Spoof Suspicion: requires BOTH large size anomaly (>120 lots) AND ultra-young age (<5ms)
        double rawDenom = (double) (bidLots1 + askLots1);
        double rawImbalance = rawDenom > 0 ? Math.abs(bidLots1 - askLots1) / rawDenom : 0.0;
        long dominantLots = Math.max(bidLots1, askLots1);
        double sizeAnomaly = clamp((dominantLots - 110.0) / 220.0, 0.0, 1.0);
        double dominantAgeNs = (bidLots1 >= askLots1) ? bidAgeNs : askAgeNs;
        double youthFactor = Math.exp(-dominantAgeNs / 5_000_000.0); // High if < 5ms old
        double cancelRatio = ewmaExternalCancelLots / (ewmaExternalCancelLots + ewmaTradeLots + 1.0);
        double instantSpoof = clamp(sizeAnomaly * rawImbalance * (0.70 * youthFactor + 0.45 * cancelRatio), 0.0, 1.0);
        spoofSuspicionScore = 0.82 * spoofSuspicionScore + 0.18 * instantSpoof;

        // 2. EWMA Realized Volatility
        if (prevMicropriceTicks > 0.0) {
            double diff = ageDiscountedMicropriceTicks - prevMicropriceTicks;
            ewmaVarTicksSq = (1.0 - VOL_ALPHA) * ewmaVarTicksSq + VOL_ALPHA * (diff * diff);
        }
        prevMicropriceTicks = ageDiscountedMicropriceTicks;

        // 3. Cont-Kukanov-Stoikov Order Flow Imbalance (OFI)
        if (prevBestBidTicks != LimitOrderBook.EMPTY_BID_TICKS && prevBestAskTicks != LimitOrderBook.EMPTY_ASK_TICKS) {
            long bidFlow;
            if (bestBid > prevBestBidTicks) {
                bidFlow = bidLots1;
            } else if (bestBid == prevBestBidTicks) {
                bidFlow = bidLots1 - prevBestBidLots;
            } else {
                bidFlow = -prevBestBidLots;
            }

            long askFlow;
            if (bestAsk < prevBestAskTicks) {
                askFlow = askLots1;
            } else if (bestAsk == prevBestAskTicks) {
                askFlow = askLots1 - prevBestAskLots;
            } else {
                askFlow = -prevBestAskLots;
            }

            double ofiStep = (double) (bidFlow - askFlow);
            ewmaDepthLots = 0.95 * ewmaDepthLots + 0.05 * Math.max(10.0, 0.5 * (bidLots1 + askLots1));
            ewmaOfi = 0.85 * ewmaOfi + 0.15 * clamp(ofiStep / ewmaDepthLots, -3.0, 3.0);
        }
        prevBestBidTicks = bestBid;
        prevBestAskTicks = bestAsk;
        prevBestBidLots = bidLots1;
        prevBestAskLots = askLots1;

        // 4. Resolve matured post-fill markouts for System 2 online learning
        resolveMaturedMarkouts(nowNs, markoutCallback);
    }

    /**
     * Updates Hawkes self-excitation and VPIN volume buckets on trade prints.
     */
    public void onTradePrint(Side takerSide, long executedLots, long nowNs) {
        decayHawkesTo(nowNs);

        double jump = HAWKES_ALPHA * clamp(executedLots / 20.0, 0.2, 4.0);
        if (takerSide == Side.BUY) {
            lambdaBuy += jump;
        } else {
            lambdaSell += jump;
        }
        ewmaTradeLots = 0.92 * ewmaTradeLots + 0.08 * executedLots;

        // Advance VPIN volume clock (handles large sweeps spanning multiple buckets!)
        long remaining = executedLots;
        while (remaining > 0) {
            long currentTotal = currentBucketBuyLots + currentBucketSellLots;
            long space = vpinBucketVolumeLots - currentTotal;
            long take = Math.min(remaining, space);
            if (takerSide == Side.BUY) {
                currentBucketBuyLots += take;
            } else {
                currentBucketSellLots += take;
            }
            remaining -= take;

            if (currentBucketBuyLots + currentBucketSellLots >= vpinBucketVolumeLots) {
                double bucketImb = Math.abs(currentBucketBuyLots - currentBucketSellLots) / (double) vpinBucketVolumeLots;
                if (vpinFilledCount == VPIN_NUM_BUCKETS) {
                    vpinRollingSum -= vpinImbalances[vpinCursor];
                } else {
                    vpinFilledCount++;
                }
                vpinImbalances[vpinCursor] = bucketImb;
                vpinRollingSum += bucketImb;
                vpinCursor = (vpinCursor + 1) % VPIN_NUM_BUCKETS;
                currentBucketBuyLots = 0L;
                currentBucketSellLots = 0L;
            }
        }
    }

    public void onExternalCancel(long canceledLots) {
        ewmaExternalCancelLots = 0.92 * ewmaExternalCancelLots + 0.08 * canceledLots;
    }

    /**
     * Enqueues one of our own fills so its realized short-horizon markout can be measured
     * once `markoutHorizonNs` elapses.
     */
    public void recordOwnFillForMarkout(
            long timestampNs,
            Side ourSide,
            long fillPriceTicks,
            long qtyLots,
            int activeBanditArm) {
        int nextTail = (markoutTail + 1) & MARKOUT_MASK;
        if (nextTail == markoutHead) {
            // Buffer full: drop oldest deterministically
            markoutHead = (markoutHead + 1) & MARKOUT_MASK;
        }
        pendingFillTsNs[markoutTail] = timestampNs;
        pendingFillPriceTicks[markoutTail] = fillPriceTicks;
        pendingFillSideSign[markoutTail] = ourSide.sign();
        pendingFillLots[markoutTail] = qtyLots;
        pendingFillArmIdx[markoutTail] = activeBanditArm;
        markoutTail = nextTail;
    }

    private void resolveMaturedMarkouts(long nowNs, MarkoutCallback callback) {
        if (ageDiscountedMicropriceTicks <= 0.0) {
            return;
        }
        while (markoutHead != markoutTail) {
            long age = nowNs - pendingFillTsNs[markoutHead];
            if (age < markoutHorizonNs) {
                break;
            }
            int sign = pendingFillSideSign[markoutHead];
            long fillPx = pendingFillPriceTicks[markoutHead];
            long lots = pendingFillLots[markoutHead];
            int arm = pendingFillArmIdx[markoutHead];

            // Positive markout = price moved in our favor (or filled at good spread);
            // Negative markout = adverse selection (price moved through our fill!).
            double markoutTicks = sign * (ageDiscountedMicropriceTicks - fillPx);
            ewmaMarkoutTicks = (resolvedMarkoutCount == 0L)
                    ? markoutTicks
                    : (0.88 * ewmaMarkoutTicks + 0.12 * markoutTicks);
            resolvedMarkoutCount++;

            if (callback != null) {
                callback.onMarkoutResolved(arm, markoutTicks, lots);
            }
            markoutHead = (markoutHead + 1) & MARKOUT_MASK;
        }
    }

    private void decayHawkesTo(long nowNs) {
        if (lastHawkesUpdateNs > 0L && nowNs > lastHawkesUpdateNs) {
            double dtSec = (nowNs - lastHawkesUpdateNs) * 1e-9;
            double decay = Math.exp(-HAWKES_BETA_PER_SEC * dtSec);
            lambdaBuy = HAWKES_MU + (lambdaBuy - HAWKES_MU) * decay;
            lambdaSell = HAWKES_MU + (lambdaSell - HAWKES_MU) * decay;
        }
        if (nowNs > lastHawkesUpdateNs) {
            lastHawkesUpdateNs = nowNs;
        }
    }

    public double micropriceTicks() {
        return ageDiscountedMicropriceTicks;
    }

    public double sigmaTicks() {
        return Math.max(MIN_VOL_TICKS, Math.sqrt(ewmaVarTicksSq));
    }

    public double normalizedOfi() {
        return clamp(ewmaOfi, -1.0, 1.0);
    }

    public double vpin() {
        if (vpinFilledCount == 0) {
            long partial = currentBucketBuyLots + currentBucketSellLots;
            if (partial == 0L) {
                return 0.20;
            }
            return Math.abs(currentBucketBuyLots - currentBucketSellLots) / (double) partial;
        }
        return clamp(vpinRollingSum / vPINCountDenominator(), 0.0, 1.0);
    }

    private double vPINCountDenominator() {
        return (double) vpinFilledCount;
    }

    public double hawkesExcitationRatio() {
        double total = lambdaBuy + lambdaSell;
        double baseline = 2.0 * HAWKES_MU;
        return total / baseline; // 1.0 = calm baseline, > 3.0 = intense burst
    }

    /**
     * Signed directional toxicity pressure in [-1, +1]:
     * +1 means intense buy-sweep pressure (protect/lift ASK!), -1 means sell-sweep pressure (protect/drop BID!).
     */
    public double directionalPressure() {
        double hawkesImb = (lambdaBuy - lambdaSell) / (lambdaBuy + lambdaSell + 1e-6);
        return clamp(0.60 * hawkesImb + 0.40 * normalizedOfi(), -1.0, 1.0);
    }

    public double spoofSuspicionScore() {
        return spoofSuspicionScore;
    }

    public double ewmaMarkoutTicks() {
        return ewmaMarkoutTicks;
    }

    public long resolvedMarkoutCount() {
        return resolvedMarkoutCount;
    }

    private static double clamp(double val, double lo, double hi) {
        return Math.max(lo, Math.min(hi, val));
    }
}
