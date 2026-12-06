package com.yubi.mm.risk;

import com.yubi.mm.core.PortfolioLedger;
import com.yubi.mm.lob.LimitOrderBook;
import com.yubi.mm.signals.BayesianRegimeFilter;
import com.yubi.mm.strategy.QuoteTarget;

/**
 * Deterministic 4-State Simplex Safety Shield & Pre-Trade Risk Gate.
 *
 * Guarantees Non-Negotiable System Invariants on EVERY single quote emission:
 * 1. Positive Spread / Zero Self-Cross: askTicks - bidTicks >= minSpreadTicks (strictly bid < ask)
 * 2. Passive Collar: bidTicks < externalBestAsk and askTicks > externalBestBid
 * 3. Hard Worst-Case Inventory Ceiling:
 *      |inventory + remainingWorkingBuyLots + newBidLots| <= maxPositionLots
 *      |inventory - remainingWorkingSellLots - newAskLots| <= maxPositionLots
 * 4. 4-State Graduated Circuit Breaker FSM:
 *      NORMAL -> DEFENSIVE -> HALT -> PROBATION_REENTRY -> NORMAL
 */
public final class SimplexSafetyShield {

    public enum State {
        NORMAL,
        DEFENSIVE,
        HALT,
        PROBATION_REENTRY
    }

    private long maxPositionLots;
    private long maxDrawdownSubTicks;
    private long minCooldownNs;
    private int requiredProbationCleanFills = 4;

    private State state = State.NORMAL;
    private long haltEnteredAtNs = 0L;
    private long episodeDrawdownAnchorSubTicks = 0L;
    private int probationCleanFills = 0;
    private int probationCalmTicks = 0;
    private long shieldInterventions = 0L;
    private long haltCount = 0L;

    public SimplexSafetyShield(long maxPositionLots, long maxDrawdownSubTicks, long minCooldownNs) {
        if (maxPositionLots <= 0 || maxDrawdownSubTicks <= 0) {
            throw new IllegalArgumentException("Risk ceilings must be strictly positive");
        }
        this.maxPositionLots = maxPositionLots;
        this.maxDrawdownSubTicks = maxDrawdownSubTicks;
        this.minCooldownNs = Math.max(0L, minCooldownNs);
    }

    public void reset() {
        state = State.NORMAL;
        haltEnteredAtNs = 0L;
        episodeDrawdownAnchorSubTicks = 0L;
        probationCleanFills = 0;
        probationCalmTicks = 0;
        shieldInterventions = 0L;
        haltCount = 0L;
    }

    /**
     * Live Defense Capability: Dynamically tighten or adjust risk boundaries at runtime without restart.
     */
    public void updateRiskCeilings(long newMaxPositionLots, long newMaxDrawdownSubTicks) {
        if (newMaxPositionLots <= 0 || newMaxDrawdownSubTicks <= 0) {
            throw new IllegalArgumentException("Invalid updated risk limits");
        }
        this.maxPositionLots = newMaxPositionLots;
        this.maxDrawdownSubTicks = newMaxDrawdownSubTicks;
    }

    public void onMarkoutFeedback(double markoutTicks) {
        if (state == State.PROBATION_REENTRY) {
            if (markoutTicks >= -0.25) {
                probationCleanFills++;
                if (probationCleanFills >= requiredProbationCleanFills) {
                    state = State.NORMAL;
                }
            } else {
                probationCleanFills = 0;
            }
        }
    }

    /**
     * Projects any proposed QuoteTarget onto the mathematically safe invariant polytope.
     *
     * @param remainingWorkingBuyLots  working buy lots that will NOT be canceled before placing this quote
     * @param remainingWorkingSellLots working sell lots that will NOT be canceled before placing this quote
     */
    public void enforceInvariants(
            QuoteTarget target,
            PortfolioLedger ledger,
            LimitOrderBook book,
            BayesianRegimeFilter belief,
            double ewmaMarkoutTicks,
            long resolvedMarkoutCount,
            long remainingWorkingBuyLots,
            long remainingWorkingSellLots,
            long nowNs) {

        long markTicks = book.hasBothSides() ? (book.midTicksX2() / 2L) : 10_000L;
        long totalDrawdown = ledger.currentDrawdownSubTicks(markTicks);
        if (totalDrawdown < episodeDrawdownAnchorSubTicks) {
            episodeDrawdownAnchorSubTicks = totalDrawdown;
        }
        long episodeDrawdown = totalDrawdown - episodeDrawdownAnchorSubTicks;
        double pToxic = belief.probToxicSweep();

        // 1. Advance 4-State Simplex Circuit Breaker FSM (Livelock-Free Episode Accounting + Statistical Sample Guard)
        boolean drawdownBreached = episodeDrawdown >= maxDrawdownSubTicks;
        boolean acuteToxicBleed = (resolvedMarkoutCount >= 12L && pToxic >= 0.92 && ewmaMarkoutTicks < -4.0);

        if (state == State.HALT) {
            boolean cooldownElapsed = (nowNs - haltEnteredAtNs) >= minCooldownNs;
            if (cooldownElapsed) {
                state = State.PROBATION_REENTRY;
                probationCleanFills = 0;
                probationCalmTicks = 0;
                episodeDrawdownAnchorSubTicks = totalDrawdown;
            }
        } else {
            if (drawdownBreached || (acuteToxicBleed && state != State.PROBATION_REENTRY)) {
                state = State.HALT;
                haltEnteredAtNs = nowNs;
                episodeDrawdownAnchorSubTicks = totalDrawdown;
                haltCount++;
                shieldInterventions++;
            } else if (state == State.PROBATION_REENTRY) {
                // Exit probation once non-acute regime persists (prevents probation lock-in under continuous background stress)
                if (pToxic < 0.75) {
                    probationCalmTicks++;
                    if (probationCalmTicks >= 25) {
                        state = State.NORMAL;
                    }
                }
            } else {
                if (pToxic >= 0.65 || episodeDrawdown >= (maxDrawdownSubTicks * 2L / 3L)) {
                    state = State.DEFENSIVE;
                } else {
                    state = State.NORMAL;
                }
            }
        }

        target.shieldState = state;

        // In HALT state (or empty book), atomically cancel all orders and emit zero size
        if (state == State.HALT || target.cancelAll || !book.hasBothSides()) {
            target.cancelAll = true;
            target.bidLots = 0L;
            target.askLots = 0L;
            return;
        }

        // 2. Apply State-Dependent Minimum Spread & Clip Scaling
        long minSpreadTicks = 2L;
        double clipMultiplier = 1.0;
        if (state == State.DEFENSIVE) {
            minSpreadTicks = 3L;
            clipMultiplier = 0.70;
        } else if (state == State.PROBATION_REENTRY) {
            minSpreadTicks = 4L;
            clipMultiplier = 0.50;
        }

        if (clipMultiplier < 1.0) {
            target.bidLots = target.bidLots > 0L ? Math.max(1L, Math.round(target.bidLots * clipMultiplier)) : 0L;
            target.askLots = target.askLots > 0L ? Math.max(1L, Math.round(target.askLots * clipMultiplier)) : 0L;
        }

        // 3. Enforce Passive Post-Only Collar & Minimum Tick Spread
        long bestBid = book.bestBidTicks();
        long bestAsk = book.bestAskTicks();

        if (target.bidTicks >= bestAsk) {
            target.bidTicks = bestAsk - 1L;
            shieldInterventions++;
        }
        if (target.askTicks <= bestBid) {
            target.askTicks = bestBid + 1L;
            shieldInterventions++;
        }

        if (target.askTicks - target.bidTicks < minSpreadTicks) {
            long mid = (target.bidTicks + target.askTicks) / 2L;
            long half = minSpreadTicks / 2L;
            target.bidTicks = Math.min(bestAsk - 1L, mid - half);
            target.askTicks = Math.max(bestBid + 1L, target.bidTicks + minSpreadTicks);
            if (target.bidTicks >= target.askTicks) {
                target.bidTicks = target.askTicks - minSpreadTicks;
            }
            shieldInterventions++;
        }

        // Clamp strictly within book tick ladder bounds
        target.bidTicks = Math.max(book.minPriceTicks(), Math.min(book.maxPriceTicks() - 1L, target.bidTicks));
        target.askTicks = Math.max(target.bidTicks + 1L, Math.min(book.maxPriceTicks(), target.askTicks));

        // 4. Hard Worst-Case Inventory Projection (Accounting for Remaining Working Orders!)
        long currentInv = ledger.inventoryLots();
        long maxAllowedNewBuy = maxPositionLots - (currentInv + remainingWorkingBuyLots);
        long maxAllowedNewSell = maxPositionLots + (currentInv - remainingWorkingSellLots);

        long clampedBidLots = Math.max(0L, Math.min(target.bidLots, maxAllowedNewBuy));
        long clampedAskLots = Math.max(0L, Math.min(target.askLots, maxAllowedNewSell));

        if (clampedBidLots != target.bidLots || clampedAskLots != target.askLots) {
            shieldInterventions++;
        }
        target.bidLots = clampedBidLots;
        target.askLots = clampedAskLots;
    }

    public State state() {
        return state;
    }

    public long maxPositionLots() {
        return maxPositionLots;
    }

    public long maxDrawdownSubTicks() {
        return maxDrawdownSubTicks;
    }

    public long shieldInterventions() {
        return shieldInterventions;
    }

    public long haltCount() {
        return haltCount;
    }
}
