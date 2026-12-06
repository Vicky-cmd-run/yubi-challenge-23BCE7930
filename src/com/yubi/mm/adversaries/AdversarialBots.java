package com.yubi.mm.adversaries;

import com.yubi.mm.core.PortfolioLedger;
import com.yubi.mm.core.Side;
import com.yubi.mm.lob.ExecutionListener;
import com.yubi.mm.lob.LimitOrderBook;
import java.util.SplittableRandom;

/**
 * Adversarial & Background Market Participants Populating the Arena:
 *
 * 1. BackgroundLiquidityProvider (ID 10): Anchors multi-level depth around lagged public value + uninformed noise trades.
 * 2. InformedLatencySniper (ID 20): Sees true fundamental jumps early and sweeps stale resting MM quotes.
 * 3. LayeredSpooferBot (ID 30): Flashes large ephemeral walls (2-4ms lifetime) to spoof microprice, then attacks the lured side!
 * 4. InventoryPredatorBot (ID 40): Detects sustained one-sided pressure and fires momentum sweeps to force MM liquidations.
 */
public final class AdversarialBots {

    private SplittableRandom rng;

    // Ledgers for tracking adversary profits (how much edge they extract from market makers!)
    private final PortfolioLedger sniperLedger;
    private final PortfolioLedger spooferLedger;
    private final PortfolioLedger predatorLedger;

    // Background resting order ring so external book refreshes cleanly without unbounded order growth
    private static final int BG_RING_SIZE = 12;
    private final long[] bgBidIds = new long[BG_RING_SIZE];
    private final long[] bgAskIds = new long[BG_RING_SIZE];
    private int bgCursor = 0;

    // Active spoof order state
    private long activeSpoofOrderId = 0L;
    private Side activeSpoofSide = Side.BUY;
    private long spoofPlacedAtNs = 0L;

    // Predator order-flow tracker
    private double signedFlowTracker = 0.0;

    private long orderSeq = 500_000_000L;

    public static final int ID_BACKGROUND = 10;
    public static final int ID_SNIPER = 20;
    public static final int ID_SPOOFER = 30;
    public static final int ID_PREDATOR = 40;

    public AdversarialBots(long initialMarkTicks, long seed) {
        this.rng = new SplittableRandom(seed);
        this.sniperLedger = new PortfolioLedger(initialMarkTicks);
        this.spooferLedger = new PortfolioLedger(initialMarkTicks);
        this.predatorLedger = new PortfolioLedger(initialMarkTicks);
    }

    public void reset(long initialMarkTicks, long seed) {
        this.rng = new SplittableRandom(seed);
        sniperLedger.reset(initialMarkTicks);
        spooferLedger.reset(initialMarkTicks);
        predatorLedger.reset(initialMarkTicks);
        activeSpoofOrderId = 0L;
        signedFlowTracker = 0.0;
        bgCursor = 0;
        for (int i = 0; i < BG_RING_SIZE; i++) {
            bgBidIds[i] = 0L;
            bgAskIds[i] = 0L;
        }
    }

    /**
     * Maintains realistic multi-level external liquidity around `publicFairTicks` and fires uninformed retail noise trades.
     */
    public void stepBackgroundAndNoise(
            LimitOrderBook book,
            long publicFairTicks,
            double noiseTradeIntensity,
            long nowNs,
            ExecutionListener listener) {

        // Rotate 2 depth levels per step so resting liquidity ages naturally (~25-60ms)
        for (int level = 1; level <= 2; level++) {
            int slot = bgCursor;
            bgCursor = (bgCursor + 1) % BG_RING_SIZE;

            if (bgBidIds[slot] != 0L) {
                book.cancelOrder(bgBidIds[slot], nowNs, listener);
                bgBidIds[slot] = 0L;
            }
            if (bgAskIds[slot] != 0L) {
                book.cancelOrder(bgAskIds[slot], nowNs, listener);
                bgAskIds[slot] = 0L;
            }

            long offset = 3L + level * 2L + rng.nextLong(0L, 3L);
            long bPx = Math.max(book.minPriceTicks() + 5L, publicFairTicks - offset);
            long aPx = Math.min(book.maxPriceTicks() - 5L, publicFairTicks + offset);
            long bQty = 25L + rng.nextLong(0L, 35L);
            long aQty = 25L + rng.nextLong(0L, 35L);

            long bId = orderSeq++;
            long aId = orderSeq++;
            if (book.submitLimitOrder(bId, ID_BACKGROUND, Side.BUY, bPx, bQty, true, nowNs, listener)) {
                bgBidIds[slot] = bId;
            }
            if (book.submitLimitOrder(aId, ID_BACKGROUND, Side.SELL, aPx, aQty, true, nowNs, listener)) {
                bgAskIds[slot] = aId;
            }
        }

        // Uninformed retail/liquidity-seeking market orders (symmetric 50/50 buy/sell)
        if (rng.nextDouble() < noiseTradeIntensity && book.hasBothSides()) {
            Side noiseSide = rng.nextBoolean() ? Side.BUY : Side.SELL;
            long qty = 6L + rng.nextLong(0L, 18L);
            book.submitMarketSweep(orderSeq++, ID_BACKGROUND, noiseSide, qty, nowNs, listener);
        }
    }

    /**
     * Informed Latency Sniper: observes `trueFundamentalTicks` BEFORE public liquidity updates!
     * Sweeps any resting quote mispriced by more than `minEdgeTicks`.
     */
    public void stepInformedSniper(
            LimitOrderBook book,
            long trueFundamentalTicks,
            double sniperAggressionProb,
            boolean forceBurst,
            long nowNs,
            ExecutionListener listener) {

        if (!book.hasBothSides()) {
            return;
        }
        sniperLedger.markToMarket(trueFundamentalTicks);

        if (!forceBurst && rng.nextDouble() > sniperAggressionProb) {
            return;
        }

        long bestAsk = book.bestAskTicks();
        long bestBid = book.bestBidTicks();
        long minEdgeTicks = 2L;

        if (trueFundamentalTicks - bestAsk >= minEdgeTicks) {
            long sweepLots = forceBurst ? 75L : (35L + rng.nextLong(0L, 45L));
            book.submitMarketSweep(orderSeq++, ID_SNIPER, Side.BUY, sweepLots, nowNs, listener);
        } else if (bestBid - trueFundamentalTicks >= minEdgeTicks) {
            long sweepLots = forceBurst ? 75L : (35L + rng.nextLong(0L, 45L));
            book.submitMarketSweep(orderSeq++, ID_SNIPER, Side.SELL, sweepLots, nowNs, listener);
        }
    }

    /**
     * Layered Spoofer Bot:
     * Phase 1: Posts massive 320-lot ephemeral order near best bid/ask to distort raw microprice.
     * Phase 2 (2-4ms later): Cancels phantom wall and immediately sweeps the opposite direction into tricked MMs!
     */
    public void stepLayeredSpoofer(
            LimitOrderBook book,
            long trueFairTicks,
            double spoofProb,
            boolean forceSpoof,
            long nowNs,
            ExecutionListener listener) {

        if (!book.hasBothSides()) {
            return;
        }
        spooferLedger.markToMarket(trueFairTicks);

        // Phase 2: Cancel active spoof after 2ms and execute predatory sweep ONLY if a rival MM took the bait!
        if (activeSpoofOrderId != 0L && (nowNs - spoofPlacedAtNs) >= 2_000_000L) {
            book.cancelOrder(activeSpoofOrderId, nowNs, listener);
            activeSpoofOrderId = 0L;

            if (!book.hasBothSides()) {
                return;
            }
            if (activeSpoofSide == Side.BUY && book.bestBidTicks() >= trueFairTicks) {
                // Rival MM lifted bid to/above true value due to phantom buy wall -> sweep lured bids aggressively!
                long sweepLots = Math.min(85L, Math.max(40L, book.bestBidLots()));
                book.submitMarketSweep(orderSeq++, ID_SPOOFER, Side.SELL, sweepLots, nowNs, listener);
            } else if (activeSpoofSide == Side.SELL && book.bestAskTicks() <= trueFairTicks) {
                // Rival MM dropped ask to/below true value due to phantom sell wall -> sweep lured asks aggressively!
                long sweepLots = Math.min(85L, Math.max(40L, book.bestAskLots()));
                book.submitMarketSweep(orderSeq++, ID_SPOOFER, Side.BUY, sweepLots, nowNs, listener);
            }
            return;
        }

        // Phase 1: Place new ephemeral spoof wall
        if (activeSpoofOrderId == 0L && (forceSpoof || rng.nextDouble() < spoofProb)) {
            activeSpoofSide = rng.nextBoolean() ? Side.BUY : Side.SELL;
            long px = (activeSpoofSide == Side.BUY)
                    ? Math.max(book.minPriceTicks(), book.bestBidTicks())
                    : Math.min(book.maxPriceTicks(), book.bestAskTicks());
            long spoofId = orderSeq++;
            if (book.submitLimitOrder(spoofId, ID_SPOOFER, activeSpoofSide, px, 340L, true, nowNs, listener)) {
                activeSpoofOrderId = spoofId;
                spoofPlacedAtNs = nowNs;
            }
        }
    }

    /**
     * Inventory Predator: tracks persistent net directional flow; when passive MMs are likely stuffed
     * with inventory, ignites a continuation burst to force stop-outs.
     */
    public void stepInventoryPredator(
            LimitOrderBook book,
            double predatorProb,
            long nowNs,
            ExecutionListener listener) {
        if (!book.hasBothSides()) {
            return;
        }
        predatorLedger.markToMarket(book.midTicksX2() / 2L);
        if (Math.abs(signedFlowTracker) > 75.0 && rng.nextDouble() < predatorProb) {
            Side pushSide = signedFlowTracker > 0 ? Side.BUY : Side.SELL;
            book.submitMarketSweep(orderSeq++, ID_PREDATOR, pushSide, 30L, nowNs, listener);
            signedFlowTracker *= 0.5;
        }
    }

    public void onOrderAccepted(int participantId, Side side, long qtyLots) {
        if (participantId == ID_SNIPER) {
            sniperLedger.onOrderAccepted(side, qtyLots);
        } else if (participantId == ID_SPOOFER) {
            spooferLedger.onOrderAccepted(side, qtyLots);
        } else if (participantId == ID_PREDATOR) {
            predatorLedger.onOrderAccepted(side, qtyLots);
        }
    }

    public void onOrderCanceled(long orderId, int participantId, Side side, long canceledLots) {
        if (participantId == ID_SNIPER) {
            sniperLedger.onOrderCanceledOrReduced(side, canceledLots);
        } else if (participantId == ID_SPOOFER) {
            spooferLedger.onOrderCanceledOrReduced(side, canceledLots);
            if (orderId == activeSpoofOrderId) {
                activeSpoofOrderId = 0L;
            }
        } else if (participantId == ID_PREDATOR) {
            predatorLedger.onOrderCanceledOrReduced(side, canceledLots);
        }
    }

    public void onTradeObserved(long makerOrderId, int makerPId, int takerPId, Side takerSide, long priceTicks, long qty, long trueFairTicks) {
        signedFlowTracker = 0.94 * signedFlowTracker + takerSide.sign() * qty;
        long fairX2 = trueFairTicks * 2L;

        if (takerPId == ID_SNIPER) {
            sniperLedger.onFill(takerSide, priceTicks, qty, 1L, fairX2, false);
        } else if (makerPId == ID_SNIPER) {
            sniperLedger.onFill(takerSide.opposite(), priceTicks, qty, 0L, fairX2, true);
        }

        if (takerPId == ID_SPOOFER) {
            spooferLedger.onFill(takerSide, priceTicks, qty, 1L, fairX2, false);
        } else if (makerPId == ID_SPOOFER) {
            spooferLedger.onFill(takerSide.opposite(), priceTicks, qty, 0L, fairX2, true);
        }

        if (takerPId == ID_PREDATOR) {
            predatorLedger.onFill(takerSide, priceTicks, qty, 1L, fairX2, false);
        } else if (makerPId == ID_PREDATOR) {
            predatorLedger.onFill(takerSide.opposite(), priceTicks, qty, 0L, fairX2, true);
        }
    }

    public PortfolioLedger sniperLedger() { return sniperLedger; }
    public PortfolioLedger spooferLedger() { return spooferLedger; }
    public PortfolioLedger predatorLedger() { return predatorLedger; }
}
