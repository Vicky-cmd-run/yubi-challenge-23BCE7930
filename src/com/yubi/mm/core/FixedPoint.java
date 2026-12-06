package com.yubi.mm.core;

/**
 * Deterministic Fixed-Point Financial Arithmetic.
 *
 * Architectural Rationale:
 * - Never use IEEE-754 double for cash/ledger accounting (accumulates rounding drift).
 * - Never use java.math.BigDecimal on the hot path (allocates immutable heap objects per op).
 *
 * Convention:
 * - Prices on the order book are integer TICKS (e.g., 1 tick = $0.01 -> $100.00 = 10_000 ticks).
 * - Ledger cash & fees are tracked in SUB_TICKS (1 tick = 10_000 sub-ticks = 1 bps of a tick)
 *   so basis-point maker rebates and taker fees remain 100% exact integers.
 */
public final class FixedPoint {

    public static final long SUB_TICKS_PER_TICK = 10_000L;
    public static final long TICKS_PER_UNIT = 100L; // $0.01 tick size
    public static final long BPS_DENOMINATOR = 10_000L;

    private FixedPoint() {}

    public static long priceToTicks(double price) {
        return Math.round(price * TICKS_PER_UNIT);
    }

    public static double ticksToPrice(long ticks) {
        return (double) ticks / TICKS_PER_UNIT;
    }

    public static long ticksToSubTicks(long ticks) {
        return Math.multiplyExact(ticks, SUB_TICKS_PER_TICK);
    }

    public static double subTicksToPrice(long subTicks) {
        return (double) subTicks / (TICKS_PER_UNIT * SUB_TICKS_PER_TICK);
    }

    /**
     * Asymmetric Bid Quantization: ALWAYS floor raw bid ticks so rounding never
     * pushes our bid closer to fair value than intended (protects spread!).
     */
    public static long quantizeBidTicks(double rawBidTicks) {
        if (Double.isNaN(rawBidTicks) || Double.isInfinite(rawBidTicks)) {
            throw new IllegalArgumentException("Non-finite rawBidTicks: " + rawBidTicks);
        }
        return (long) Math.floor(rawBidTicks);
    }

    /**
     * Asymmetric Ask Quantization: ALWAYS ceil raw ask ticks so rounding never
     * pulls our ask closer to fair value than intended (protects spread!).
     */
    public static long quantizeAskTicks(double rawAskTicks) {
        if (Double.isNaN(rawAskTicks) || Double.isInfinite(rawAskTicks)) {
            throw new IllegalArgumentException("Non-finite rawAskTicks: " + rawAskTicks);
        }
        return (long) Math.ceil(rawAskTicks);
    }

    /**
     * Exact integer notional value in sub-ticks for (priceTicks * qtyLots).
     */
    public static long notionalSubTicks(long priceTicks, long qtyLots) {
        long tickNotional = Math.multiplyExact(priceTicks, qtyLots);
        return Math.multiplyExact(tickNotional, SUB_TICKS_PER_TICK);
    }

    /**
     * Exact fee/rebate calculation in sub-ticks given signed bps (positive = fee, negative = rebate).
     */
    public static long computeFeeSubTicks(long priceTicks, long qtyLots, long feeBps) {
        long tickNotional = Math.multiplyExact(priceTicks, qtyLots);
        // Since SUB_TICKS_PER_TICK == BPS_DENOMINATOR == 10_000, 1 bps of notional = tickNotional sub-ticks!
        return Math.multiplyExact(tickNotional, feeBps);
    }
}
