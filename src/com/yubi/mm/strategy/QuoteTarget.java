package com.yubi.mm.strategy;

import com.yubi.mm.risk.SimplexSafetyShield;

/**
 * Pre-allocated mutable Quote Decision carrier emitted by System 1 and filtered by the Safety Shield.
 * Zero heap allocations per decision cycle.
 */
public final class QuoteTarget {

    public long bidTicks;
    public long bidLots;
    public long askTicks;
    public long askLots;
    public boolean cancelAll;

    // Diagnostics for telemetry & auditability
    public double reservationPriceTicks;
    public double rawHalfSpreadTicks;
    public int selectedBanditArm;
    public SimplexSafetyShield.State shieldState = SimplexSafetyShield.State.NORMAL;

    public void reset() {
        bidTicks = 0L;
        bidLots = 0L;
        askTicks = 0L;
        askLots = 0L;
        cancelAll = false;
        reservationPriceTicks = 0.0;
        rawHalfSpreadTicks = 0.0;
        selectedBanditArm = 0;
        shieldState = SimplexSafetyShield.State.NORMAL;
    }
}
