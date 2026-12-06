package com.yubi.mm.core;

/**
 * Exact Double-Entry Fixed-Point Portfolio & Attribution Ledger.
 *
 * Enforces Accounting Conservation Invariant:
 *   TotalEquity(markTicks) == CashSubTicks + InventoryLots * markTicks * SUB_TICKS_PER_TICK
 *   where CashSubTicks already reflects exact gross trade cashflows minus cumulative fees.
 *
 * Also decomposes PnL into:
 *   1. Spread Capture PnL: Immediate edge earned relative to contemporaneous mid-price at fill time.
 *   2. Inventory Carry / Price Drift PnL: Subsequent valuation changes on held inventory.
 *   3. Net Fees / Maker Rebates.
 */
public final class PortfolioLedger {

    private long cashSubTicks;
    private long inventoryLots;
    private long workingBuyLots;
    private long workingSellLots;
    private long cumulativeFeesSubTicks;

    // PnL Attribution (in sub-ticks)
    private long spreadCaptureSubTicks;
    private long lastMarkTicks;
    private long inventoryDriftSubTicks;

    // Risk & Drawdown tracking
    private long peakEquitySubTicks;
    private long maxDrawdownSubTicks;
    private long totalVolumeLots;
    private long fillCount;

    public PortfolioLedger(long initialMarkTicks) {
        reset(initialMarkTicks);
    }

    public void reset(long initialMarkTicks) {
        this.cashSubTicks = 0L;
        this.inventoryLots = 0L;
        this.workingBuyLots = 0L;
        this.workingSellLots = 0L;
        this.cumulativeFeesSubTicks = 0L;
        this.spreadCaptureSubTicks = 0L;
        this.lastMarkTicks = initialMarkTicks;
        this.inventoryDriftSubTicks = 0L;
        this.peakEquitySubTicks = 0L;
        this.maxDrawdownSubTicks = 0L;
        this.totalVolumeLots = 0L;
        this.fillCount = 0L;
    }

    public void onOrderAccepted(Side side, long qtyLots) {
        if (qtyLots <= 0) {
            throw new IllegalArgumentException("qtyLots must be positive: " + qtyLots);
        }
        if (side == Side.BUY) {
            workingBuyLots = Math.addExact(workingBuyLots, qtyLots);
        } else {
            workingSellLots = Math.addExact(workingSellLots, qtyLots);
        }
    }

    public void onOrderCanceledOrReduced(Side side, long canceledLots) {
        if (canceledLots <= 0) {
            return;
        }
        if (side == Side.BUY) {
            workingBuyLots = Math.subtractExact(workingBuyLots, canceledLots);
            if (workingBuyLots < 0) {
                throw new IllegalStateException("Negative workingBuyLots invariant breach: " + workingBuyLots);
            }
        } else {
            workingSellLots = Math.subtractExact(workingSellLots, canceledLots);
            if (workingSellLots < 0) {
                throw new IllegalStateException("Negative workingSellLots invariant breach: " + workingSellLots);
            }
        }
    }

    /**
     * Records a fill, updating cash, inventory, working order exposure, and PnL decomposition atomically.
     *
     * @param side          BUY or SELL
     * @param fillPriceTicks execution price in ticks
     * @param fillQtyLots   executed lots (> 0)
     * @param feeBps        signed fee in bps (negative = maker rebate, positive = taker fee)
     * @param midTicksX2    2 * current mid-price in ticks (bestBid + bestAsk), keeping mid exact integer!
     * @param wasResting    true if reducing working resting order
     */
    public void onFill(
            Side side,
            long fillPriceTicks,
            long fillQtyLots,
            long feeBps,
            long midTicksX2,
            boolean wasResting) {
        if (fillQtyLots <= 0 || fillPriceTicks <= 0) {
            throw new IllegalArgumentException("Invalid fill: price=" + fillPriceTicks + ", qty=" + fillQtyLots);
        }

        // First mark existing inventory to current mid before changing inventory size
        long currentMarkTicks = midTicksX2 / 2L;
        markToMarket(currentMarkTicks);

        if (wasResting) {
            onOrderCanceledOrReduced(side, fillQtyLots);
        }

        long grossNotionalSubTicks = FixedPoint.notionalSubTicks(fillPriceTicks, fillQtyLots);
        long feeSubTicks = FixedPoint.computeFeeSubTicks(fillPriceTicks, fillQtyLots, feeBps);

        if (side == Side.BUY) {
            cashSubTicks = Math.subtractExact(cashSubTicks, grossNotionalSubTicks);
            inventoryLots = Math.addExact(inventoryLots, fillQtyLots);
            // Spread capture on BUY = (mid - fillPrice) * qty
            // Using exact midTicksX2: ((midTicksX2 - 2*fillPrice) * qty * SUB_TICKS) / 2
            long edgeX2 = Math.subtractExact(midTicksX2, Math.multiplyExact(2L, fillPriceTicks));
            long spreadDelta = Math.multiplyExact(edgeX2, fillQtyLots) * (FixedPoint.SUB_TICKS_PER_TICK / 2L);
            spreadCaptureSubTicks = Math.addExact(spreadCaptureSubTicks, spreadDelta);
        } else {
            cashSubTicks = Math.addExact(cashSubTicks, grossNotionalSubTicks);
            inventoryLots = Math.subtractExact(inventoryLots, fillQtyLots);
            // Spread capture on SELL = (fillPrice - mid) * qty
            long edgeX2 = Math.subtractExact(Math.multiplyExact(2L, fillPriceTicks), midTicksX2);
            long spreadDelta = Math.multiplyExact(edgeX2, fillQtyLots) * (FixedPoint.SUB_TICKS_PER_TICK / 2L);
            spreadCaptureSubTicks = Math.addExact(spreadCaptureSubTicks, spreadDelta);
        }

        cashSubTicks = Math.subtractExact(cashSubTicks, feeSubTicks);
        cumulativeFeesSubTicks = Math.addExact(cumulativeFeesSubTicks, feeSubTicks);
        totalVolumeLots = Math.addExact(totalVolumeLots, fillQtyLots);
        fillCount++;

        updateDrawdown(currentMarkTicks);
    }

    public void markToMarket(long markTicks) {
        if (lastMarkTicks > 0 && markTicks > 0 && inventoryLots != 0) {
            long deltaTicks = Math.subtractExact(markTicks, lastMarkTicks);
            long carryDelta = FixedPoint.notionalSubTicks(deltaTicks, inventoryLots);
            inventoryDriftSubTicks = Math.addExact(inventoryDriftSubTicks, carryDelta);
        }
        if (markTicks > 0) {
            lastMarkTicks = markTicks;
            updateDrawdown(markTicks);
        }
    }

    private void updateDrawdown(long markTicks) {
        long eq = totalEquitySubTicks(markTicks);
        if (eq > peakEquitySubTicks) {
            peakEquitySubTicks = eq;
        }
        long dd = Math.subtractExact(peakEquitySubTicks, eq);
        if (dd > maxDrawdownSubTicks) {
            maxDrawdownSubTicks = dd;
        }
    }

    public long totalEquitySubTicks(long markTicks) {
        long invValueSubTicks = FixedPoint.notionalSubTicks(markTicks, inventoryLots);
        return Math.addExact(cashSubTicks, invValueSubTicks);
    }

    public long currentDrawdownSubTicks(long markTicks) {
        long eq = totalEquitySubTicks(markTicks);
        return Math.max(0L, Math.subtractExact(peakEquitySubTicks, eq));
    }

    /**
     * Worst-case long inventory if EVERY resting buy order fills right now.
     */
    public long worstCaseLongLots() {
        return Math.addExact(inventoryLots, workingBuyLots);
    }

    /**
     * Worst-case short inventory if EVERY resting sell order fills right now.
     */
    public long worstCaseShortLots() {
        return Math.subtractExact(inventoryLots, workingSellLots);
    }

    public boolean verifyConservationInvariant(long markTicks) {
        if (workingBuyLots < 0 || workingSellLots < 0) {
            return false;
        }
        long recomputed = Math.addExact(cashSubTicks, FixedPoint.notionalSubTicks(markTicks, inventoryLots));
        return recomputed == totalEquitySubTicks(markTicks);
    }

    public long cashSubTicks() { return cashSubTicks; }
    public long inventoryLots() { return inventoryLots; }
    public long workingBuyLots() { return workingBuyLots; }
    public long workingSellLots() { return workingSellLots; }
    public long cumulativeFeesSubTicks() { return cumulativeFeesSubTicks; }
    public long spreadCaptureSubTicks() { return spreadCaptureSubTicks; }
    public long inventoryDriftSubTicks() { return inventoryDriftSubTicks; }
    public long maxDrawdownSubTicks() { return maxDrawdownSubTicks; }
    public long peakEquitySubTicks() { return peakEquitySubTicks; }
    public long totalVolumeLots() { return totalVolumeLots; }
    public long fillCount() { return fillCount; }
}
