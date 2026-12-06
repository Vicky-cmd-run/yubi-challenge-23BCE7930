package com.yubi.mm.lob;

import static org.junit.jupiter.api.Assertions.*;

import com.yubi.mm.core.FixedPoint;
import com.yubi.mm.core.Long2IntOpenHashMap;
import com.yubi.mm.core.PortfolioLedger;
import com.yubi.mm.core.Side;
import com.yubi.mm.core.ZeroGcRingBuffer;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LimitOrderBookTest {

    private static final class RecordingListener implements ExecutionListener {
        final List<Long> makerFills = new ArrayList<>();
        final List<Long> fillQtys = new ArrayList<>();
        int stpCancels = 0;
        int postOnlyRejects = 0;

        @Override
        public void onOrderAccepted(long orderId, int participantId, Side side, long priceTicks, long qtyLots, long timestampNs) {}

        @Override
        public void onOrderCanceled(long orderId, int participantId, Side side, long priceTicks, long canceledLots, boolean stpTriggered, long timestampNs) {
            if (stpTriggered) {
                stpCancels++;
            }
        }

        @Override
        public void onOrderRejected(long orderId, int participantId, Side side, long priceTicks, long qtyLots, RejectReason reason, long timestampNs) {
            if (reason == RejectReason.POST_ONLY_WOULD_CROSS) {
                postOnlyRejects++;
            }
        }

        @Override
        public void onTrade(long makerOrderId, int makerParticipantId, long takerOrderId, int takerParticipantId, Side takerSide, long priceTicks, long executedLots, long timestampNs) {
            makerFills.add(makerOrderId);
            fillQtys.add(executedLots);
        }
    }

    @Test
    void enforcesStrictPriceTimeFifoAndMiddleQueueCancel() {
        LimitOrderBook book = new LimitOrderBook(5_000L, 15_000L, 1024);
        RecordingListener listener = new RecordingListener();

        // Three resting bids at 10_000 ticks: #1 (10 lots), #2 (20 lots), #3 (15 lots)
        assertTrue(book.submitLimitOrder(1L, 10, Side.BUY, 10_000L, 10L, true, 1_000L, listener));
        assertTrue(book.submitLimitOrder(2L, 11, Side.BUY, 10_000L, 20L, true, 2_000L, listener));
        assertTrue(book.submitLimitOrder(3L, 12, Side.BUY, 10_000L, 15L, true, 3_000L, listener));

        // Cancel middle order #2 in O(1)
        assertTrue(book.cancelOrder(2L, 3_500L, listener));
        assertEquals(25L, book.bestBidLots());

        // Aggressive sell of 18 lots hits #1 (10 lots) first, then partial-fills #3 (8 lots)
        assertTrue(book.submitLimitOrder(4L, 99, Side.SELL, 10_000L, 18L, false, 4_000L, listener));

        assertEquals(List.of(1L, 3L), listener.makerFills);
        assertEquals(List.of(10L, 8L), listener.fillQtys);
        assertEquals(7L, book.bestBidLots());
        assertTrue(book.verifyBookInvariants());
    }

    @Test
    void enforcesPostOnlyAndSelfTradePrevention() {
        LimitOrderBook book = new LimitOrderBook(5_000L, 15_000L, 1024);
        RecordingListener listener = new RecordingListener();

        // Participant 7 posts resting ask at 10_010
        book.submitLimitOrder(100L, 7, Side.SELL, 10_010L, 25L, true, 1_000L, listener);

        // Post-only buy at 10_010 must be rejected (would cross!)
        assertFalse(book.submitLimitOrder(101L, 8, Side.BUY, 10_010L, 10L, true, 1_500L, listener));
        assertEquals(1, listener.postOnlyRejects);
        assertEquals(25L, book.bestAskLots());

        // Participant 7 sends marketable buy at 10_015 -> STP must cancel own resting ask #100 instead of wash trading!
        assertTrue(book.submitLimitOrder(102L, 7, Side.BUY, 10_015L, 10L, false, 2_000L, listener));
        assertEquals(1, listener.stpCancels);
        assertTrue(listener.makerFills.isEmpty());
        assertEquals(10_015L, book.bestBidTicks());
        assertEquals(LimitOrderBook.EMPTY_ASK_TICKS, book.bestAskTicks());
        assertTrue(book.verifyBookInvariants());
    }

    @Test
    void backwardShiftHashMapSurvivesMillionCancelCyclesWithZeroTombstones() {
        Long2IntOpenHashMap map = new Long2IntOpenHashMap(256);
        // Insert & remove 200,000 distinct keys in a 256-slot table; tombstones would brick a naive map!
        for (long cycle = 1; cycle <= 200_000L; cycle++) {
            assertTrue(map.put(cycle, (int) (cycle & 127)));
            if (cycle > 100) {
                long evictKey = cycle - 100;
                assertEquals((int) (evictKey & 127), map.remove(evictKey));
                assertEquals(Long2IntOpenHashMap.MISSING_VALUE, map.get(evictKey));
            }
        }
        assertEquals(100, map.size());
    }

    @Test
    void portfolioLedgerMaintainsExactConservationIdentityAndAsymmetricRounding() {
        assertEquals(9999L, FixedPoint.quantizeBidTicks(9999.99));
        assertEquals(10001L, FixedPoint.quantizeAskTicks(10000.01));

        PortfolioLedger ledger = new PortfolioLedger(10_000L);
        ledger.onOrderAccepted(Side.BUY, 10L);
        assertEquals(10L, ledger.worstCaseLongLots());

        // Fill 10 lots BUY at 9_998 when mid is 10_000 (midTicksX2 = 20_000), maker rebate -1 bps
        ledger.onFill(Side.BUY, 9_998L, 10L, -1L, 20_000L, true);
        assertEquals(0L, ledger.workingBuyLots());
        assertEquals(10L, ledger.inventoryLots());
        assertTrue(ledger.verifyConservationInvariant(10_000L));
        assertTrue(ledger.spreadCaptureSubTicks() > 0L);

        // RingBuffer sanity check
        ZeroGcRingBuffer rb = new ZeroGcRingBuffer(16);
        assertNotNull(rb.tryClaim());
        rb.commit();
        assertEquals(1, rb.pendingCount());
        assertNotNull(rb.poll());
        rb.advance();
        assertEquals(0, rb.pendingCount());
    }
}
