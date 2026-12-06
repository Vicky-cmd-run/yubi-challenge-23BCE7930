package com.yubi.mm.sim;

import com.yubi.mm.adversaries.AdversarialBots;
import com.yubi.mm.adversaries.BaselineMarketMakers;
import com.yubi.mm.agent.MarketMakerAgent;
import com.yubi.mm.core.FixedPoint;
import com.yubi.mm.core.MarketEvent;
import com.yubi.mm.core.Side;
import com.yubi.mm.core.ZeroGcRingBuffer;
import com.yubi.mm.lob.ExecutionListener;
import com.yubi.mm.lob.LimitOrderBook;
import com.yubi.mm.strategy.DiscountedExp3Bandit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Deterministic 6-Agent Tournament Engine & Live War-Room Simulator.
 *
 * Orchestrates head-to-head competition on a shared L3 FIFO LimitOrderBook between:
 * - Participant 1: Our Shielded Adversarial Market-Making Agent (GLFT + HMM + Hawkes/VPIN + EXP3 + Simplex Shield)
 * - Participant 2: Naive Symmetric MM (Baseline #1)
 * - Participant 3: Pure Avellaneda-Stoikov MM (Baseline #2)
 * - Participant 10: Background Multi-Level Liquidity & Retail Noise Flow
 * - Participant 20: Informed Latency Sniper (5ms alpha on Merton jumps)
 * - Participant 30: Layered Book Spoofer (340-lot phantom flash walls)
 * - Participant 40: Inventory Predator (momentum-ignition sweeps)
 */
public final class TournamentSimulator implements ExecutionListener {

    public record ScenarioConfig(
            String name,
            int totalTicks,
            double baseVolTicks,
            double jumpProb,
            double maxJumpTicks,
            double noiseTradeIntensity,
            double sniperProb,
            double spoofProb,
            double predatorProb,
            long seed) {}

    public static final ScenarioConfig[] BENCHMARK_SUITE = {
        new ScenarioConfig("1_CALM_MEAN_REVERTING",     8_000, 0.55, 0.002,  8.0, 0.55, 0.05, 0.02, 0.02, 101L),
        new ScenarioConfig("2_TOXIC_SNIPER_SHOCKS",     8_000, 0.95, 0.035, 22.0, 0.45, 0.65, 0.05, 0.15, 202L),
        new ScenarioConfig("3_SPOOF_IGNITION_ATTACK",   8_000, 0.90, 0.026, 20.0, 0.45, 0.55, 0.55, 0.45, 303L),
        new ScenarioConfig("4_FULL_6_AGENT_TOURNAMENT", 12_000, 0.90, 0.028, 20.0, 0.52, 0.55, 0.32, 0.28, 404L)
    };

    public record BenchmarkResult(
            String scenarioName,
            int ticks,
            double ourPnlDollars,
            double spreadCaptureDollars,
            double inventoryDriftDollars,
            double netRebatesDollars,
            double maxDrawdownDollars,
            double sharpeRatio,
            long ourFills,
            long maxAbsInventory,
            double pureAsPnlDollars,
            double naiveMmPnlDollars,
            double sniperPnlDollars,
            long p50LatencyNs,
            long p99LatencyNs,
            long p999LatencyNs,
            long shieldInterventions,
            long haltCount,
            boolean allInvariantsHeld) {}

    public static final int ID_OUR_AGENT = 1;
    public static final int ID_NAIVE_MM = 2;
    public static final int ID_PURE_AS_MM = 3;

    private static final long MIN_BOOK_TICKS = 5_000L;   // $50.00
    private static final long MAX_BOOK_TICKS = 15_000L;  // $150.00
    private static final long INITIAL_TICKS = 10_000L;   // $100.00
    private static final long STEP_DURATION_NS = 1_000_000L; // 1ms per tick

    private final ZeroGcRingBuffer eventBus;
    private final LimitOrderBook book;
    private final MertonJumpDiffusionProcess fundamental;
    private final MarketMakerAgent ourAgent;
    private final BaselineMarketMakers.NaiveSymmetricMM naiveRival;
    private final BaselineMarketMakers.PureAvellanedaStoikovMM pureAsRival;
    private final AdversarialBots adversaries;

    // Scratch arrays for zero-allocation L2 depth snapshot extraction
    private final long[] scratchBidPx = new long[6];
    private final long[] scratchBidQty = new long[6];
    private final long[] scratchAskPx = new long[6];
    private final long[] scratchAskQty = new long[6];

    // Live War-Room Interactive Trigger Flags
    private final AtomicBoolean triggerSniperBurst = new AtomicBoolean(false);
    private final AtomicBoolean triggerSpoofBurst = new AtomicBoolean(false);

    // Online Sharpe Welford accumulators (sampled every 50 ticks)
    private double lastWindowEquityDollars = 0.0;
    private long returnSamples = 0L;
    private double returnMean = 0.0;
    private double returnM2 = 0.0;
    private long observedMaxAbsInventory = 0L;
    private boolean allInvariantsHeld = true;

    private ScenarioConfig activeScenario = BENCHMARK_SUITE[3];
    private long currentTick = 0L;
    private long currentTimeNs = 10_000_000L;

    public TournamentSimulator(long seed) {
        this.eventBus = new ZeroGcRingBuffer(64);
        this.book = new LimitOrderBook(MIN_BOOK_TICKS, MAX_BOOK_TICKS, 16_384);
        this.fundamental = new MertonJumpDiffusionProcess(MIN_BOOK_TICKS, MAX_BOOK_TICKS, INITIAL_TICKS, seed);
        // Equal ECN maker rebate (-1 bps) across all three competing Market Makers for fair tournament parity
        this.ourAgent = new MarketMakerAgent(
                ID_OUR_AGENT,
                INITIAL_TICKS,
                18L,                                // baseClipLots
                80L,                                // maxPositionLots
                FixedPoint.ticksToSubTicks(3_500L), // $35.00 drawdown circuit breaker
                35_000_000L,                        // 35ms halt cooldown before probation re-entry
                -1L,                                // -1 bps ECN maker rebate
                seed ^ 0xCAFEBABEL);
        this.naiveRival = new BaselineMarketMakers.NaiveSymmetricMM(ID_NAIVE_MM, INITIAL_TICKS, 18L, 80L, -1L);
        this.pureAsRival = new BaselineMarketMakers.PureAvellanedaStoikovMM(ID_PURE_AS_MM, INITIAL_TICKS, 18L, 80L, -1L);
        this.adversaries = new AdversarialBots(INITIAL_TICKS, seed ^ 0xDEADBEEFL);
        reset(BENCHMARK_SUITE[3]);
    }

    public void reset(ScenarioConfig config) {
        this.activeScenario = config;
        this.currentTick = 0L;
        this.currentTimeNs = 10_000_000L;
        this.eventBus.clear();
        this.book.reset();
        this.fundamental.reset(INITIAL_TICKS, config.seed());
        this.ourAgent.reset(INITIAL_TICKS, config.seed() ^ 0xCAFEBABEL);
        this.naiveRival.reset(INITIAL_TICKS);
        this.pureAsRival.reset(INITIAL_TICKS);
        this.adversaries.reset(INITIAL_TICKS, config.seed() ^ 0xDEADBEEFL);
        this.lastWindowEquityDollars = 0.0;
        this.returnSamples = 0L;
        this.returnMean = 0.0;
        this.returnM2 = 0.0;
        this.observedMaxAbsInventory = 0L;
        this.allInvariantsHeld = true;

        // Seed initial external book depth
        for (int i = 0; i < 6; i++) {
            adversaries.stepBackgroundAndNoise(book, INITIAL_TICKS, 0.0, currentTimeNs, this);
            currentTimeNs += 1_000_000L;
        }
    }

    /**
     * Executes a single 1ms tournament tick dispatched through ZeroGcRingBuffer across all 6 competing participants.
     */
    public void stepTick() {
        currentTick++;
        currentTimeNs += STEP_DURATION_NS;

        // Publish tick event onto Zero-GC RingBuffer (single-writer sequential dispatch)
        MarketEvent ev = eventBus.tryClaim();
        if (ev != null) {
            ev.type = MarketEvent.Type.QUOTE_UPDATE_TICK;
            ev.timestampNs = currentTimeNs;
            ev.auxCode = (int) (currentTick % 3L);
            eventBus.commit();
        }

        MarketEvent polled = eventBus.poll();
        if (polled == null) {
            return;
        }
        int turn = polled.auxCode;
        long tickNowNs = polled.timestampNs;
        eventBus.advance();

        // 1. Evolve latent fundamental & lagged public price
        fundamental.step(
                activeScenario.baseVolTicks(),
                activeScenario.jumpProb(),
                activeScenario.maxJumpTicks(),
                0.008);

        long trueTicks = fundamental.trueFundamentalTicks();
        long publicTicks = fundamental.publicPerceivedTicks();

        // 2. Informed Latency Sniper acts BEFORE slow market makers refresh quotes on jumps!
        boolean forceSniper = triggerSniperBurst.getAndSet(false);
        adversaries.stepInformedSniper(book, trueTicks, activeScenario.sniperProb(), forceSniper, tickNowNs, this);

        // 3. Layered Spoofer & Inventory Predator act
        boolean forceSpoof = triggerSpoofBurst.getAndSet(false);
        adversaries.stepLayeredSpoofer(book, trueTicks, activeScenario.spoofProb(), forceSpoof, tickNowNs + 100_000L, this);
        adversaries.stepInventoryPredator(book, activeScenario.predatorProb(), tickNowNs + 200_000L, this);

        // 4. Background depth refresh + uninformed retail liquidity takers
        adversaries.stepBackgroundAndNoise(book, publicTicks, activeScenario.noiseTradeIntensity(), tickNowNs + 300_000L, this);

        // 5. Competing Market Makers update resting quotes (fair round-robin rotation eliminates timestamp bias!)
        if (turn == 0) {
            ourAgent.onMarketTick(book, tickNowNs + 400_000L, this);
            pureAsRival.onTick(book, tickNowNs + 450_000L, this);
            naiveRival.onTick(book, tickNowNs + 500_000L, this);
        } else if (turn == 1) {
            pureAsRival.onTick(book, tickNowNs + 400_000L, this);
            naiveRival.onTick(book, tickNowNs + 450_000L, this);
            ourAgent.onMarketTick(book, tickNowNs + 500_000L, this);
        } else {
            naiveRival.onTick(book, tickNowNs + 400_000L, this);
            ourAgent.onMarketTick(book, tickNowNs + 450_000L, this);
            pureAsRival.onTick(book, tickNowNs + 500_000L, this);
        }

        // 6. Verify Core System Invariants continuously
        long absInv = Math.abs(ourAgent.ledger().inventoryLots());
        if (absInv > observedMaxAbsInventory) {
            observedMaxAbsInventory = absInv;
        }
        long maxPos = ourAgent.shield().maxPositionLots();
        if (ourAgent.ledger().worstCaseLongLots() > maxPos || ourAgent.ledger().worstCaseShortLots() < -maxPos) {
            allInvariantsHeld = false;
        }
        if (ourAgent.activeBidLots() > 0 && ourAgent.activeAskLots() > 0
                && ourAgent.activeBidTicks() >= ourAgent.activeAskTicks()) {
            allInvariantsHeld = false;
        }
        long mark = book.hasBothSides() ? (book.midTicksX2() / 2L) : trueTicks;
        if (!ourAgent.ledger().verifyConservationInvariant(mark)) {
            allInvariantsHeld = false;
        }

        // 7. Update online Sharpe accumulator every 50 ticks
        if (currentTick % 50L == 0L) {
            double eq = FixedPoint.subTicksToPrice(ourAgent.ledger().totalEquitySubTicks(mark));
            double ret = eq - lastWindowEquityDollars;
            lastWindowEquityDollars = eq;
            returnSamples++;
            double delta = ret - returnMean;
            returnMean += delta / returnSamples;
            returnM2 += delta * (ret - returnMean);
        }
    }

    public BenchmarkResult runScenarioHeadless(ScenarioConfig config, boolean warmupOnly) {
        reset(config);
        for (int t = 0; t < config.totalTicks(); t++) {
            stepTick();
        }
        if (warmupOnly) {
            return null;
        }
        long mark = book.hasBothSides() ? (book.midTicksX2() / 2L) : fundamental.trueFundamentalTicks();
        return new BenchmarkResult(
                config.name(),
                config.totalTicks(),
                FixedPoint.subTicksToPrice(ourAgent.ledger().totalEquitySubTicks(mark)),
                FixedPoint.subTicksToPrice(ourAgent.ledger().spreadCaptureSubTicks()),
                FixedPoint.subTicksToPrice(ourAgent.ledger().inventoryDriftSubTicks()),
                -FixedPoint.subTicksToPrice(ourAgent.ledger().cumulativeFeesSubTicks()),
                FixedPoint.subTicksToPrice(ourAgent.ledger().maxDrawdownSubTicks()),
                computeSharpeRatio(),
                ourAgent.ledger().fillCount(),
                observedMaxAbsInventory,
                FixedPoint.subTicksToPrice(pureAsRival.ledger().totalEquitySubTicks(mark)),
                FixedPoint.subTicksToPrice(naiveRival.ledger().totalEquitySubTicks(mark)),
                FixedPoint.subTicksToPrice(adversaries.sniperLedger().totalEquitySubTicks(mark)),
                ourAgent.latencyHistogram().getValueAtPercentile(50.0),
                ourAgent.latencyHistogram().getValueAtPercentile(99.0),
                ourAgent.latencyHistogram().getValueAtPercentile(99.9),
                ourAgent.shield().shieldInterventions(),
                ourAgent.shield().haltCount(),
                allInvariantsHeld && book.verifyBookInvariants());
    }

    public double computeSharpeRatio() {
        if (returnSamples < 5L) {
            return 0.0;
        }
        double variance = returnM2 / (returnSamples - 1L);
        if (variance <= 1e-12) {
            return 0.0;
        }
        // Annualized-equivalent scaling across 50-tick windows
        return (returnMean / Math.sqrt(variance)) * Math.sqrt(250.0);
    }

    public void populateSnapshot(TelemetrySnapshot snap) {
        long mark = book.hasBothSides() ? (book.midTicksX2() / 2L) : fundamental.trueFundamentalTicks();
        snap.tickIndex = currentTick;
        snap.timestampMs = currentTimeNs / 1_000_000L;
        snap.scenarioName = activeScenario.name();

        snap.trueFundamentalPrice = FixedPoint.ticksToPrice(fundamental.trueFundamentalTicks());
        snap.midPrice = book.hasBothSides() ? (FixedPoint.ticksToPrice(book.bestBidTicks()) + FixedPoint.ticksToPrice(book.bestAskTicks())) * 0.5 : snap.trueFundamentalPrice;
        snap.microPrice = ourAgent.sensors().micropriceTicks() > 0 ? ourAgent.sensors().micropriceTicks() / FixedPoint.TICKS_PER_UNIT : snap.midPrice;
        snap.reservationPrice = ourAgent.lastQuoteTarget().reservationPriceTicks > 0
                ? ourAgent.lastQuoteTarget().reservationPriceTicks / FixedPoint.TICKS_PER_UNIT
                : snap.midPrice;

        snap.agentBidPrice = ourAgent.activeBidLots() > 0 ? FixedPoint.ticksToPrice(ourAgent.activeBidTicks()) : 0.0;
        snap.agentBidLots = ourAgent.activeBidLots();
        snap.agentAskPrice = ourAgent.activeAskLots() > 0 ? FixedPoint.ticksToPrice(ourAgent.activeAskTicks()) : 0.0;
        snap.agentAskLots = ourAgent.activeAskLots();

        snap.inventoryLots = ourAgent.ledger().inventoryLots();
        snap.maxPositionLots = ourAgent.shield().maxPositionLots();
        snap.shieldState = ourAgent.shield().state().name();
        snap.shieldInterventions = ourAgent.shield().shieldInterventions();
        snap.haltCount = ourAgent.shield().haltCount();

        snap.agentTotalPnl = FixedPoint.subTicksToPrice(ourAgent.ledger().totalEquitySubTicks(mark));
        snap.spreadCapturePnl = FixedPoint.subTicksToPrice(ourAgent.ledger().spreadCaptureSubTicks());
        snap.inventoryDriftPnl = FixedPoint.subTicksToPrice(ourAgent.ledger().inventoryDriftSubTicks());
        snap.netFeesRebates = -FixedPoint.subTicksToPrice(ourAgent.ledger().cumulativeFeesSubTicks());
        snap.maxDrawdown = FixedPoint.subTicksToPrice(ourAgent.ledger().maxDrawdownSubTicks());
        snap.sharpeRatio = computeSharpeRatio();
        snap.totalFills = ourAgent.ledger().fillCount();
        snap.totalVolumeLots = ourAgent.ledger().totalVolumeLots();

        snap.pureAsRivalPnl = FixedPoint.subTicksToPrice(pureAsRival.ledger().totalEquitySubTicks(mark));
        snap.pureAsInventory = pureAsRival.ledger().inventoryLots();
        snap.naiveRivalPnl = FixedPoint.subTicksToPrice(naiveRival.ledger().totalEquitySubTicks(mark));
        snap.naiveInventory = naiveRival.ledger().inventoryLots();
        snap.sniperPnl = FixedPoint.subTicksToPrice(adversaries.sniperLedger().totalEquitySubTicks(mark));
        snap.spooferPnl = FixedPoint.subTicksToPrice(adversaries.spooferLedger().totalEquitySubTicks(mark));
        snap.predatorPnl = FixedPoint.subTicksToPrice(adversaries.predatorLedger().totalEquitySubTicks(mark));

        snap.probBenign = ourAgent.belief().probBenign();
        snap.probToxic = ourAgent.belief().probToxicSweep();
        snap.probSpoof = ourAgent.belief().probSpoof();
        snap.vpin = ourAgent.sensors().vpin();
        snap.hawkesRatio = ourAgent.sensors().hawkesExcitationRatio();
        snap.ofi = ourAgent.sensors().normalizedOfi();
        snap.spoofScore = ourAgent.sensors().spoofSuspicionScore();
        snap.ewmaMarkoutTicks = ourAgent.sensors().ewmaMarkoutTicks();

        int armIdx = ourAgent.bandit().currentArmIdx();
        snap.activeArmName = DiscountedExp3Bandit.ARMS[armIdx].name();
        for (int i = 0; i < 4; i++) {
            snap.armProbabilities[i] = ourAgent.bandit().armProbability(i);
        }

        snap.bidDepthCount = book.copyTopLevels(Side.BUY, 6, scratchBidPx, scratchBidQty);
        for (int i = 0; i < snap.bidDepthCount; i++) {
            snap.bidDepthPrices[i] = FixedPoint.ticksToPrice(scratchBidPx[i]);
            snap.bidDepthLots[i] = scratchBidQty[i];
        }
        snap.askDepthCount = book.copyTopLevels(Side.SELL, 6, scratchAskPx, scratchAskQty);
        for (int i = 0; i < snap.askDepthCount; i++) {
            snap.askDepthPrices[i] = FixedPoint.ticksToPrice(scratchAskPx[i]);
            snap.askDepthLots[i] = scratchAskQty[i];
        }

        snap.latencyP50Ns = ourAgent.latencyHistogram().getValueAtPercentile(50.0);
        snap.latencyP99Ns = ourAgent.latencyHistogram().getValueAtPercentile(99.0);
        snap.latencyP999Ns = ourAgent.latencyHistogram().getValueAtPercentile(99.9);
    }

    // --- Interactive Live War-Room Controls ---
    public void injectFlashShockTicks(long deltaTicks) {
        fundamental.injectShockTicks(deltaTicks);
    }

    public void triggerSniperAttack() {
        fundamental.injectShockTicks(16L);
        triggerSniperBurst.set(true);
    }

    public void triggerSpoofAttack() {
        triggerSpoofBurst.set(true);
    }

    public void updateMaxPositionCeiling(long newMaxPosLots) {
        ourAgent.shield().updateRiskCeilings(newMaxPosLots, ourAgent.shield().maxDrawdownSubTicks());
    }

    // --- ExecutionListener Callbacks Routing Back to Participants ---

    @Override
    public void onOrderAccepted(long orderId, int participantId, Side side, long priceTicks, long qtyLots, long timestampNs) {
        ourAgent.onExchangeOrderAccepted(orderId, participantId, side, priceTicks, qtyLots);
        naiveRival.onAccepted(orderId, participantId, side, qtyLots);
        pureAsRival.onAccepted(orderId, participantId, side, qtyLots);
        adversaries.onOrderAccepted(participantId, side, qtyLots);
    }

    @Override
    public void onOrderCanceled(long orderId, int participantId, Side side, long priceTicks, long canceledLots, boolean stpTriggered, long timestampNs) {
        ourAgent.onExchangeOrderCanceled(orderId, participantId, side, canceledLots);
        naiveRival.onCanceled(orderId, participantId, side, canceledLots);
        pureAsRival.onCanceled(orderId, participantId, side, canceledLots);
        adversaries.onOrderCanceled(orderId, participantId, side, canceledLots);
    }

    @Override
    public void onOrderRejected(long orderId, int participantId, Side side, long priceTicks, long qtyLots, RejectReason reason, long timestampNs) {}

    @Override
    public void onTrade(long makerOrderId, int makerParticipantId, long takerOrderId, int takerParticipantId, Side takerSide, long priceTicks, long executedLots, long timestampNs) {
        long midX2 = book.hasBothSides() ? book.midTicksX2() : (priceTicks * 2L);
        ourAgent.onExchangeTrade(makerOrderId, makerParticipantId, takerOrderId, takerParticipantId, takerSide, priceTicks, executedLots, midX2, timestampNs);
        naiveRival.onTrade(makerOrderId, makerParticipantId, takerParticipantId, takerSide, priceTicks, executedLots, midX2);
        pureAsRival.onTrade(makerOrderId, makerParticipantId, takerParticipantId, takerSide, priceTicks, executedLots, midX2);
        adversaries.onTradeObserved(makerOrderId, makerParticipantId, takerParticipantId, takerSide, priceTicks, executedLots, fundamental.trueFundamentalTicks());
    }

    public MarketMakerAgent ourAgent() { return ourAgent; }
    public LimitOrderBook book() { return book; }
}
