package com.yubi.mm.core;

/**
 * Mutable Flyweight Market/Execution Event reused inside ZeroGcRingBuffer.
 * Zero heap objects are allocated per tick during simulation or live trading.
 */
public final class MarketEvent {

    public enum Type {
        NONE,
        ADD_LIMIT_ORDER,
        CANCEL_ORDER,
        MARKET_SWEEP,
        QUOTE_UPDATE_TICK,
        REGIME_SHOCK
    }

    public long sequenceId;
    public long timestampNs;
    public Type type = Type.NONE;
    public int participantId;
    public long orderId;
    public Side side = Side.BUY;
    public long priceTicks;
    public long qtyLots;
    public boolean postOnly;
    public int auxCode;

    public void reset() {
        this.sequenceId = 0L;
        this.timestampNs = 0L;
        this.type = Type.NONE;
        this.participantId = 0;
        this.orderId = 0L;
        this.side = Side.BUY;
        this.priceTicks = 0L;
        this.qtyLots = 0L;
        this.postOnly = false;
        this.auxCode = 0;
    }

    public void copyFrom(MarketEvent other) {
        this.sequenceId = other.sequenceId;
        this.timestampNs = other.timestampNs;
        this.type = other.type;
        this.participantId = other.participantId;
        this.orderId = other.orderId;
        this.side = other.side;
        this.priceTicks = other.priceTicks;
        this.qtyLots = other.qtyLots;
        this.postOnly = other.postOnly;
        this.auxCode = other.auxCode;
    }
}
