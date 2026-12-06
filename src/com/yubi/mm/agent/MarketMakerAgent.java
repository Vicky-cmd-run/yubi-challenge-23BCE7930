package com.yubi.mm.agent;

import com.yubi.mm.core.PortfolioLedger;
import com.yubi.mm.core.Side;
import com.yubi.mm.lob.ExecutionListener;
import com.yubi.mm.lob.LimitOrderBook;
import com.yubi.mm.risk.SimplexSafetyShield;
import com.yubi.mm.signals.BayesianRegimeFilter;
import com.yubi.mm.signals.MicrostructureSensors;
import com.yubi.mm.strategy.DiscountedExp3Bandit;
import com.yubi.mm.strategy.GlftSystem1Policy;
import com.yubi.mm.strategy.QuoteTarget;
import org.HdrHistogram.Histogram;

/**
 * Complete Autonomous Adversarial Market-Making Agent.
 *
 * Unifies the 5 Agentic Layers inside a single-writer deterministic state machine:
 *   1. Perception:     MicrostructureSensors (Age-Microprice, EWMA Vol, OFI, Hawkes, VPIN, Markouts)
 *   2. Belief Model:   BayesianRegimeFilter (Online 3-State HMM over Benign, Toxic, Spoof)
 *   3. Dual Policy:    GlftSystem1Policy (<1 us reflex) + DiscountedExp3Bandit (online meta-learning)
 *   4. Safety Shield:  SimplexSafetyShield (4-state circuit breaker + worst-case inventory projection)
 *   5. Execution:      Anti-flicker FIFO queue-priority-preserving quote manager + HdrHistogram telemetry
 */
public final class MarketMakerAgent implements MicrostructureSensors.MarkoutCallback {

    private final int participantId;
    private final long makerRebateBps; // e.g., -1L bps rebate (or 0L / +1L fee)
    private final PortfolioLedger ledger;
    private final MicrostructureSensors sensors;
    private final BayesianRegimeFilter belief;
    private final DiscountedExp3Bandit bandit;
    private final GlftSystem1Policy system1;
    private final SimplexSafetyShield shield;
    private final QuoteTarget scratchTarget = new QuoteTarget();
    private final Histogram decisionLatencyNsHist;

    // Active resting order tracking (at most 1 resting bid + 1 resting ask for clean FIFO priority)
    private long activeBidOrderId = 0L;
    private long activeBidTicks = 0L;
    private long activeBidLots = 0L;

    private long activeAskOrderId = 0L;
    private long activeAskTicks = 0L;
    private long activeAskLots = 0L;

    private long nextOrderIdSeq;

    public MarketMakerAgent(
            int participantId,
            long initialMarkTicks,
            long baseClipLots,
            long maxPositionLots,
            long maxDrawdownSubTicks,
            long cooldownNs,
            long makerRebateBps,
            long seed) {
        this.participantId = participantId;
        this.makerRebateBps = makerRebateBps;
        this.ledger = new PortfolioLedger(initialMarkTicks);
        this.sensors = new MicrostructureSensors(participantId, 80L, 15_000_000L); // 15ms markout horizon
        this.belief = new BayesianRegimeFilter();
        this.bandit = new DiscountedExp3Bandit(seed);
        this.system1 = new GlftSystem1Policy(baseClipLots);
        this.shield = new SimplexSafetyShield(maxPositionLots, maxDrawdownSubTicks, cooldownNs);
        // Tracks 1 ns to 100 ms with 3 significant digits
        this.decisionLatencyNsHist = new Histogram(1L, 100_000_000L, 3);
        this.nextOrderIdSeq = participantId * 100_000_000L + 1L;
    }

    public void reset(long initialMarkTicks, long seed) {
        ledger.reset(initialMarkTicks);
        sensors.reset();
        belief.reset();
        bandit.reset(seed);
        shield.reset();
        decisionLatencyNsHist.reset();
        activeBidOrderId = 0L;
        activeBidTicks = 0L;
        activeBidLots = 0L;
        activeAskOrderId = 0L;
        activeAskTicks = 0L;
        activeAskLots = 0L;
    }

    @Override
    public void onMarkoutResolved(int banditArmIdx, double markoutTicks, long qtyLots) {
        bandit.onMarkoutFeedback(banditArmIdx, markoutTicks, qtyLots);
        shield.onMarkoutFeedback(markoutTicks);
    }

    /**
     * Core Tick-to-Quote Cycle: perceives LOB state, updates Bayesian belief, selects Bandit arm,
     * computes GLFT quote, passes through Simplex Safety Shield, and reconciles resting quotes.
     */
    public void onMarketTick(LimitOrderBook book, long nowNs, ExecutionListener exchangeListener) {
        long startNs = System.nanoTime();

        // 1. Perception update + markout resolution
        sensors.onBookUpdate(book, nowNs, this);
        if (book.hasBothSides()) {
            ledger.markToMarket(book.midTicksX2() / 2L);
        }

        // 2. Belief state update (Bayesian 3-State HMM)
        belief.update(
                sensors.vpin(),
                sensors.hawkesExcitationRatio(),
                Math.abs(sensors.normalizedOfi()),
                sensors.spoofSuspicionScore(),
                sensors.ewmaMarkoutTicks());

        // 3. System 2 Bandit arm selection + System 1 GLFT policy calculation
        int armIdx = bandit.selectArmForTick(belief.probToxicSweep(), belief.probSpoof());
        DiscountedExp3Bandit.ArmProfile arm = bandit.armProfile(armIdx);

        system1.computeQuote(
                book,
                sensors,
                belief,
                arm,
                armIdx,
                ledger.inventoryLots(),
                shield.maxPositionLots(),
                scratchTarget);

        // 4. Safety Shield projection (assuming we cancel stale quotes before placing replacements -> 0 remaining working)
        shield.enforceInvariants(
                scratchTarget,
                ledger,
                book,
                belief,
                sensors.ewmaMarkoutTicks(),
                sensors.resolvedMarkoutCount(),
                0L,
                0L,
                nowNs);

        long decisionElapsedNs = Math.max(1L, System.nanoTime() - startNs);
        decisionLatencyNsHist.recordValue(Math.min(decisionElapsedNs, 99_999_999L));

        // 5. Reconcile Quotes on LOB (Preserving FIFO queue priority if price matches and size is safe!)
        reconcileQuotes(book, nowNs, exchangeListener);
    }

    private void reconcileQuotes(LimitOrderBook book, long nowNs, ExecutionListener listener) {
        if (scratchTarget.cancelAll) {
            cancelActiveBid(book, nowNs, listener);
            cancelActiveAsk(book, nowNs, listener);
            return;
        }

        // Prevent crossing our own resting ask when raising bid: cancel ask first if needed
        if (activeAskOrderId != 0L && scratchTarget.bidLots > 0 && scratchTarget.bidTicks >= activeAskTicks) {
            cancelActiveAsk(book, nowNs, listener);
        }
        if (activeBidOrderId != 0L && scratchTarget.askLots > 0 && scratchTarget.askTicks <= activeBidTicks) {
            cancelActiveBid(book, nowNs, listener);
        }

        // Reconcile BID
        if (scratchTarget.bidLots <= 0L) {
            cancelActiveBid(book, nowNs, listener);
        } else {
            boolean keepExistingBid = (activeBidOrderId != 0L)
                    && (activeBidTicks == scratchTarget.bidTicks)
                    && (ledger.inventoryLots() + activeBidLots <= shield.maxPositionLots())
                    && (Math.abs(activeBidLots - scratchTarget.bidLots) <= Math.max(2L, scratchTarget.bidLots / 3L));

            if (!keepExistingBid) {
                cancelActiveBid(book, nowNs, listener);
                long orderId = nextOrderIdSeq++;
                book.submitLimitOrder(orderId, participantId, Side.BUY, scratchTarget.bidTicks, scratchTarget.bidLots, true, nowNs, listener);
            }
        }

        // Reconcile ASK
        if (scratchTarget.askLots <= 0L) {
            cancelActiveAsk(book, nowNs, listener);
        } else {
            boolean keepExistingAsk = (activeAskOrderId != 0L)
                    && (activeAskTicks == scratchTarget.askTicks)
                    && (ledger.inventoryLots() - activeAskLots >= -shield.maxPositionLots())
                    && (Math.abs(activeAskLots - scratchTarget.askLots) <= Math.max(2L, scratchTarget.askLots / 3L));

            if (!keepExistingAsk) {
                cancelActiveAsk(book, nowNs, listener);
                long orderId = nextOrderIdSeq++;
                book.submitLimitOrder(orderId, participantId, Side.SELL, scratchTarget.askTicks, scratchTarget.askLots, true, nowNs, listener);
            }
        }
    }

    private void cancelActiveBid(LimitOrderBook book, long nowNs, ExecutionListener listener) {
        if (activeBidOrderId != 0L) {
            book.cancelOrder(activeBidOrderId, nowNs, listener);
        }
    }

    private void cancelActiveAsk(LimitOrderBook book, long nowNs, ExecutionListener listener) {
        if (activeAskOrderId != 0L) {
            book.cancelOrder(activeAskOrderId, nowNs, listener);
        }
    }

    // --- Exchange Execution Callbacks ---

    public void onExchangeOrderAccepted(long orderId, int pId, Side side, long priceTicks, long qtyLots) {
        if (pId != participantId) {
            return;
        }
        ledger.onOrderAccepted(side, qtyLots);
        if (side == Side.BUY) {
            activeBidOrderId = orderId;
            activeBidTicks = priceTicks;
            activeBidLots = qtyLots;
        } else {
            activeAskOrderId = orderId;
            activeAskTicks = priceTicks;
            activeAskLots = qtyLots;
        }
    }

    public void onExchangeOrderCanceled(long orderId, int pId, Side side, long canceledLots) {
        if (pId != participantId) {
            sensors.onExternalCancel(canceledLots);
            return;
        }
        ledger.onOrderCanceledOrReduced(side, canceledLots);
        if (side == Side.BUY && orderId == activeBidOrderId) {
            activeBidOrderId = 0L;
            activeBidTicks = 0L;
            activeBidLots = 0L;
        } else if (side == Side.SELL && orderId == activeAskOrderId) {
            activeAskOrderId = 0L;
            activeAskTicks = 0L;
            activeAskLots = 0L;
        }
    }

    public void onExchangeTrade(
            long makerOrderId,
            int makerParticipantId,
            long takerOrderId,
            int takerParticipantId,
            Side takerSide,
            long priceTicks,
            long executedLots,
            long midTicksX2,
            long timestampNs) {

        sensors.onTradePrint(takerSide, executedLots, timestampNs);

        long safeMidX2 = midTicksX2 > 0L ? midTicksX2 : (priceTicks * 2L);

        if (makerParticipantId == participantId) {
            Side ourSide = takerSide.opposite();
            ledger.onFill(ourSide, priceTicks, executedLots, makerRebateBps, safeMidX2, true);
            sensors.recordOwnFillForMarkout(timestampNs, ourSide, priceTicks, executedLots, bandit.currentArmIdx());

            if (ourSide == Side.BUY && makerOrderId == activeBidOrderId) {
                activeBidLots -= executedLots;
                if (activeBidLots <= 0L) {
                    activeBidOrderId = 0L;
                    activeBidTicks = 0L;
                    activeBidLots = 0L;
                }
            } else if (ourSide == Side.SELL && makerOrderId == activeAskOrderId) {
                activeAskLots -= executedLots;
                if (activeAskLots <= 0L) {
                    activeAskOrderId = 0L;
                    activeAskTicks = 0L;
                    activeAskLots = 0L;
                }
            }
        } else if (takerParticipantId == participantId) {
            ledger.onFill(takerSide, priceTicks, executedLots, Math.abs(makerRebateBps) + 2L, safeMidX2, false);
            sensors.recordOwnFillForMarkout(timestampNs, takerSide, priceTicks, executedLots, bandit.currentArmIdx());
        }
    }

    public int participantId() { return participantId; }
    public PortfolioLedger ledger() { return ledger; }
    public MicrostructureSensors sensors() { return sensors; }
    public BayesianRegimeFilter belief() { return belief; }
    public DiscountedExp3Bandit bandit() { return bandit; }
    public SimplexSafetyShield shield() { return shield; }
    public QuoteTarget lastQuoteTarget() { return scratchTarget; }
    public Histogram latencyHistogram() { return decisionLatencyNsHist; }
    public long activeBidTicks() { return activeBidTicks; }
    public long activeBidLots() { return activeBidLots; }
    public long activeAskTicks() { return activeAskTicks; }
    public long activeAskLots() { return activeAskLots; }
}
