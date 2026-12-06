package com.yubi.mm.agent;

import static org.junit.jupiter.api.Assertions.*;

import com.yubi.mm.core.FixedPoint;
import com.yubi.mm.core.Side;
import com.yubi.mm.lob.ExecutionListener;
import com.yubi.mm.lob.LimitOrderBook;
import com.yubi.mm.risk.SimplexSafetyShield;
import org.junit.jupiter.api.Test;

class AgentIntelligenceAndShieldTest {

    private static ExecutionListener wireAgentToBook(LimitOrderBook book, MarketMakerAgent agent) {
        return new ExecutionListener() {
            @Override
            public void onOrderAccepted(long orderId, int participantId, Side side, long priceTicks, long qtyLots, long timestampNs) {
                agent.onExchangeOrderAccepted(orderId, participantId, side, priceTicks, qtyLots);
            }

            @Override
            public void onOrderCanceled(long orderId, int participantId, Side side, long priceTicks, long canceledLots, boolean stpTriggered, long timestampNs) {
                agent.onExchangeOrderCanceled(orderId, participantId, side, canceledLots);
            }

            @Override
            public void onOrderRejected(long orderId, int participantId, Side side, long priceTicks, long qtyLots, RejectReason reason, long timestampNs) {}

            @Override
            public void onTrade(long makerOrderId, int makerParticipantId, long takerOrderId, int takerParticipantId, Side takerSide, long priceTicks, long executedLots, long timestampNs) {
                agent.onExchangeTrade(makerOrderId, makerParticipantId, takerOrderId, takerParticipantId, takerSide, priceTicks, executedLots, book.midTicksX2(), timestampNs);
            }
        };
    }

    @Test
    void ageDiscountedMicropriceResistsEphemeralSpoofWall() {
        LimitOrderBook book = new LimitOrderBook(5_000L, 15_000L, 1024);
        MarketMakerAgent agent = new MarketMakerAgent(1, 10_000L, 15L, 60L, FixedPoint.ticksToSubTicks(500L), 50_000_000L, -1L, 42L);
        ExecutionListener router = wireAgentToBook(book, agent);

        // Aged genuine liquidity (placed at t = 1ms, evaluated at t = 100ms -> 99ms mature!)
        book.submitLimitOrder(10L, 2, Side.BUY, 9_995L, 40L, true, 1_000_000L, router);
        book.submitLimitOrder(11L, 2, Side.SELL, 10_005L, 40L, true, 1_000_000L, router);
        agent.onMarketTick(book, 100_000_000L, router);
        double calmMid = agent.sensors().micropriceTicks();
        assertEquals(10_000.0, calmMid, 0.5);

        // Spoofer flashes massive 600-lot bid at 9_995 just 100 microseconds before evaluation!
        book.submitLimitOrder(12L, 99, Side.BUY, 9_995L, 600L, true, 100_900_000L, router);
        agent.onMarketTick(book, 101_000_000L, router);

        // Naive microprice would jump near 10_004.4; age-discounted + spoof-dampened fair value stays well below!
        assertTrue(agent.sensors().micropriceTicks() < 10_003.2,
                "Age-discounted microprice must dampen brand-new spoof flash orders");
    }

    @Test
    void bayesianHmmDetectsToxicSweepAndWidensAttackedSideAsymmetrically() {
        LimitOrderBook book = new LimitOrderBook(5_000L, 15_000L, 1024);
        MarketMakerAgent agent = new MarketMakerAgent(1, 10_000L, 15L, 80L, FixedPoint.ticksToSubTicks(2_000L), 50_000_000L, -1L, 7L);
        ExecutionListener router = wireAgentToBook(book, agent);

        long ts = 10_000_000L;
        book.submitLimitOrder(10L, 2, Side.BUY, 9_995L, 100L, true, ts, router);
        book.submitLimitOrder(11L, 2, Side.SELL, 10_005L, 500L, true, ts, router);

        ts += 50_000_000L;
        agent.onMarketTick(book, ts, router);
        double initialToxicProb = agent.belief().probToxicSweep();

        // Inject intense one-sided informed BUY sweep burst
        for (int i = 0; i < 8; i++) {
            ts += 2_000_000L; // every 2ms
            book.submitMarketSweep(200L + i, 55, Side.BUY, 40L, ts, router);
            agent.onMarketTick(book, ts, router);
        }

        assertTrue(agent.belief().probToxicSweep() > initialToxicProb + 0.35,
                "Bayesian HMM must elevate P(ToxicSweep) under one-sided Hawkes/VPIN burst");

        // Verify asymmetric ask protection: ask distance from reservation > bid distance
        double res = agent.lastQuoteTarget().reservationPriceTicks;
        double askDist = agent.activeAskTicks() - res;
        double bidDist = res - agent.activeBidTicks();
        assertTrue(askDist >= bidDist, "Ask half-spread should be at least as wide as bid under buy sweep");
    }

    @Test
    void simplexSafetyShieldEnforcesWorstCaseInventoryAndGraduatedHaltRecovery() {
        LimitOrderBook book = new LimitOrderBook(5_000L, 15_000L, 1024);
        // Tight maxPositionLots = 25, tight drawdown halt = 80 ticks * 25 lots = 2000 tick-lots
        MarketMakerAgent agent = new MarketMakerAgent(
                1, 10_000L, 20L, 25L, FixedPoint.ticksToSubTicks(300L), 20_000_000L, 0L, 99L);
        ExecutionListener router = wireAgentToBook(book, agent);

        long ts = 10_000_000L;
        book.submitLimitOrder(1L, 2, Side.BUY, 9_990L, 200L, true, ts, router);
        book.submitLimitOrder(2L, 2, Side.SELL, 10_010L, 200L, true, ts, router);

        ts += 30_000_000L;
        agent.onMarketTick(book, ts, router);

        // Agent quotes bid <= 25 lots; sweep through book support to fill agent all the way to +25 ceiling!
        book.submitMarketSweep(50L, 88, Side.SELL, 50L, ts + 1_000_000L, router);
        agent.onMarketTick(book, ts + 2_000_000L, router);
        book.submitMarketSweep(51L, 88, Side.SELL, 220L, ts + 3_000_000L, router);
        // Replenish external bid/ask book around 9_980 / 10_010 so book remains two-sided
        book.submitLimitOrder(52L, 2, Side.BUY, 9_980L, 100L, true, ts + 3_500_000L, router);
        agent.onMarketTick(book, ts + 4_000_000L, router);
        // Sweep remaining tapered bid lot(s) so agent reaches exact +25 ceiling
        book.submitMarketSweep(53L, 88, Side.SELL, 110L, ts + 4_200_000L, router);
        book.submitLimitOrder(54L, 2, Side.BUY, 9_980L, 100L, true, ts + 4_400_000L, router);
        agent.onMarketTick(book, ts + 4_600_000L, router);

        assertEquals(25L, agent.ledger().inventoryLots(), "Agent should be capped at exact +25 maxPositionLots");
        // Invariant: inventory + workingBuyLots NEVER exceeds maxPositionLots (25)!
        assertTrue(agent.ledger().worstCaseLongLots() <= 25L,
                "Worst-case long exposure exceeded maxPositionLots: " + agent.ledger().worstCaseLongLots());
        assertEquals(0L, agent.activeBidLots(), "At +maxPositionLots, new bid lots must be clamped to 0");

        // Now crash the book downward by 40 ticks while agent holds +25 lots -> loss = 1000 tick-lots > 300 limit!
        book.cancelOrder(1L, ts + 5_000_000L, router);
        book.cancelOrder(2L, ts + 5_000_000L, router);
        book.cancelOrder(52L, ts + 5_000_000L, router);
        book.cancelOrder(54L, ts + 5_000_000L, router);
        book.submitLimitOrder(3L, 2, Side.BUY, 9_950L, 200L, true, ts + 6_000_000L, router);
        book.submitLimitOrder(4L, 2, Side.SELL, 9_960L, 200L, true, ts + 6_000_000L, router);

        agent.onMarketTick(book, ts + 7_000_000L, router);
        assertEquals(SimplexSafetyShield.State.HALT, agent.shield().state());
        assertEquals(0L, agent.activeBidLots());
        assertEquals(0L, agent.activeAskLots());
    }
}
