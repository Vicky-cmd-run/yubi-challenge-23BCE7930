package com.yubi.mm.lob;

import com.yubi.mm.core.Side;

/**
 * Zero-allocation primitive callback interface for matching-engine lifecycle notifications.
 */
public interface ExecutionListener {

    enum RejectReason {
        PRICE_OUT_OF_BOUNDS,
        INVALID_QUANTITY,
        DUPLICATE_ORDER_ID,
        SLAB_POOL_EXHAUSTED,
        POST_ONLY_WOULD_CROSS
    }

    void onOrderAccepted(long orderId, int participantId, Side side, long priceTicks, long qtyLots, long timestampNs);

    void onOrderCanceled(long orderId, int participantId, Side side, long priceTicks, long canceledLots, boolean stpTriggered, long timestampNs);

    void onOrderRejected(long orderId, int participantId, Side side, long priceTicks, long qtyLots, RejectReason reason, long timestampNs);

    void onTrade(
            long makerOrderId,
            int makerParticipantId,
            long takerOrderId,
            int takerParticipantId,
            Side takerSide,
            long priceTicks,
            long executedLots,
            long timestampNs);
}
