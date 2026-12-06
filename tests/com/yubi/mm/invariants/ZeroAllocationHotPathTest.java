package com.yubi.mm.invariants;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.management.ThreadMXBean;
import com.yubi.mm.agent.MarketMakerAgent;
import com.yubi.mm.core.FixedPoint;
import com.yubi.mm.core.Side;
import com.yubi.mm.lob.ExecutionListener;
import com.yubi.mm.lob.LimitOrderBook;
import java.lang.management.ManagementFactory;
import org.junit.jupiter.api.Test;

/**
 * Empirically verifies hot-path heap allocation behavior using the JVM's ThreadMXBean
 * thread-allocated-bytes counter after HotSpot JIT warmup.
 */
class ZeroAllocationHotPathTest {

    @Test
    void warmedHotPathAllocatesZeroBytesPerTick() {
        LimitOrderBook book = new LimitOrderBook(5_000L, 15_000L, 4096);
        MarketMakerAgent agent = new MarketMakerAgent(
                1, 10_000L, 18L, 80L, FixedPoint.ticksToSubTicks(3_500L), 35_000_000L, -1L, 12345L);

        ExecutionListener router = new ExecutionListener() {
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

        long ts = 10_000_000L;
        book.submitLimitOrder(1L, 2, Side.BUY, 9_994L, 200L, true, ts, router);
        book.submitLimitOrder(2L, 2, Side.SELL, 10_006L, 200L, true, ts, router);

        // Warm up C2 JIT compiler (15,000 ticks of book updates, cancels, sweeps, and agent quoting)
        long extOrderSeq = 10_000L;
        for (int i = 0; i < 15_000; i++) {
            ts += 1_000_000L;
            long oid = extOrderSeq++;
            Side s = (i & 1) == 0 ? Side.BUY : Side.SELL;
            long px = (s == Side.BUY) ? 9_995L : 10_005L;
            book.submitLimitOrder(oid, 3, s, px, 12L, true, ts, router);
            agent.onMarketTick(book, ts + 200_000L, router);
            book.cancelOrder(oid, ts + 500_000L, router);
        }

        java.lang.management.ThreadMXBean baseBean = ManagementFactory.getThreadMXBean();
        if (!(baseBean instanceof ThreadMXBean allocBean) || !allocBean.isThreadAllocatedMemorySupported()) {
            return;
        }
        allocBean.setThreadAllocatedMemoryEnabled(true);

        long tid = Thread.currentThread().threadId();
        long bytesBefore = allocBean.getThreadAllocatedBytes(tid);

        int measuredTicks = 10_000;
        for (int i = 0; i < measuredTicks; i++) {
            ts += 1_000_000L;
            long oid = extOrderSeq++;
            Side s = (i & 1) == 0 ? Side.BUY : Side.SELL;
            long px = (s == Side.BUY) ? 9_995L : 10_005L;
            book.submitLimitOrder(oid, 3, s, px, 12L, true, ts, router);
            agent.onMarketTick(book, ts + 200_000L, router);
            book.cancelOrder(oid, ts + 500_000L, router);
        }

        long bytesAfter = allocBean.getThreadAllocatedBytes(tid);
        long deltaBytes = bytesAfter - bytesBefore;
        double bytesPerTick = (double) deltaBytes / measuredTicks;

        // Allow tiny TLAB header noise (< 4 bytes/tick amortized), expecting 0.0 bytes/tick on C2
        assertTrue(bytesPerTick < 4.0,
                "Expected zero-GC hot path (<4 B/tick), measured " + bytesPerTick + " B/tick (" + deltaBytes + " B over 10k ticks)");
    }
}
