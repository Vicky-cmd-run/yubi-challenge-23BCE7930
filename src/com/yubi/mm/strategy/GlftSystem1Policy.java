package com.yubi.mm.strategy;

import com.yubi.mm.core.FixedPoint;
import com.yubi.mm.lob.LimitOrderBook;
import com.yubi.mm.signals.BayesianRegimeFilter;
import com.yubi.mm.signals.MicrostructureSensors;

/**
 * System 1 Fast Reflex Quoting Engine (< 1 microsecond execution, 0 heap allocations).
 *
 * Mathematical Formulation (Bounded-Inventory GLFT / Avellaneda-Stoikov + Asymmetric Toxicity):
 *
 * 1. Anti-Spoof Fair Value Anchor:
 *      s_fair = (1 - p_spoof) * s_ageMicro + p_spoof * s_mid
 *    (When spoofing is detected, anchors back toward neutral mid-price so phantom walls cannot lure us!)
 *
 * 2. Non-Linear Inventory Skew (Protects against Inventory Predators near +/- Q_max):
 *      q_norm = q / Q_max  in [-1, +1]
 *      skew_inv = q * gamma * sigma^2 + cubicPenalty * (q_norm^3) * sigma
 *      r(s, q) = s_fair - skew_inv + directionalDrift
 *
 * 3. Asymmetric Directional Toxicity Half-Spreads:
 *      delta_base = (1 / gamma) * ln(1 + gamma / kappa) + 0.5 * gamma * sigma^2
 *      toxShield  = alpha_tox * (p_toxic * 1.5 + 0.4 * p_spoof) * sigma
 *    If directionalPressure > 0 (informed BUY sweep attacking the ask):
 *      delta_ask = delta_base + toxShield * (1 + directionalPressure)
 *      delta_bid = delta_base + toxShield * (1 - 0.35 * directionalPressure)
 *    And symmetrically when directionalPressure < 0 (informed SELL sweep attacking the bid).
 */
public final class GlftSystem1Policy {

    private final long baseClipLots;

    public GlftSystem1Policy(long baseClipLots) {
        if (baseClipLots <= 0) {
            throw new IllegalArgumentException("baseClipLots must be > 0: " + baseClipLots);
        }
        this.baseClipLots = baseClipLots;
    }

    public void computeQuote(
            LimitOrderBook book,
            MicrostructureSensors sensors,
            BayesianRegimeFilter belief,
            DiscountedExp3Bandit.ArmProfile arm,
            int armIdx,
            long currentInventoryLots,
            long maxPositionLots,
            QuoteTarget out) {

        out.reset();
        out.selectedBanditArm = armIdx;

        if (!book.hasBothSides() || maxPositionLots <= 0L) {
            out.cancelAll = true;
            return;
        }

        double midTicks = 0.5 * (book.bestBidTicks() + book.bestAskTicks());
        double microTicks = sensors.micropriceTicks() > 0.0 ? sensors.micropriceTicks() : midTicks;

        double pToxic = belief.probToxicSweep();
        double pSpoof = belief.probSpoof();
        double sigma = sensors.sigmaTicks();
        double dirPressure = sensors.directionalPressure(); // [-1, +1]

        // 1. Fair-value anchor dampened against spoofing manipulation
        double fairValueTicks = (1.0 - pSpoof) * microTicks + pSpoof * midTicks;

        // 2. Non-linear GLFT inventory skew + directional short-term alpha drift
        double gamma = arm.riskAversionGamma();
        double kappa = arm.arrivalKappa();
        double qNorm = Math.max(-1.0, Math.min(1.0, (double) currentInventoryLots / maxPositionLots));
        double cubicWallPenalty = 3.5 * (qNorm * qNorm * qNorm) * sigma;
        double inventorySkewTicks = (currentInventoryLots * gamma * (sigma * sigma) * 0.15) + cubicWallPenalty;

        double effectiveToxic = (pToxic > 0.30) ? (pToxic - 0.25) : 0.0;
        double effectiveSpoof = (pSpoof > 0.35) ? (pSpoof - 0.30) : 0.0;

        // Shift reservation in direction of flow ONLY when Bayesian HMM indicates informed toxicity (never chase benign noise!)
        double informedFlowShift = (1.0 - pSpoof) * effectiveToxic * dirPressure * sigma * 1.25;
        double reservationTicks = fairValueTicks - inventorySkewTicks + informedFlowShift;

        // 3. Base GLFT half-spread + Asymmetric Adverse-Selection Shield
        // Preserve competitive ~1.15 - 1.45 tick half-spread in calm markets (avoid over-narrowing margin to 1 tick
        // when book spread is already wide), expanding sharply and asymmetrically under toxic sweeps!
        double glftBaseHalfSpread = 1.12 + 0.14 * gamma * sigma * sigma;
        double toxMagnitude = arm.toxicityAlpha() * (2.05 * effectiveToxic + 0.35 * effectiveSpoof) * sigma;

        double bidToxAdd;
        double askToxAdd;
        if (dirPressure >= 0.0) {
            // Informed buyers sweeping upward -> aggressively protect ASK!
            askToxAdd = toxMagnitude * (1.0 + 1.15 * dirPressure);
            bidToxAdd = toxMagnitude * Math.max(0.25, 1.0 - 0.40 * dirPressure);
        } else {
            // Informed sellers sweeping downward -> aggressively protect BID!
            double sellMag = -dirPressure;
            bidToxAdd = toxMagnitude * (1.0 + 1.15 * sellMag);
            askToxAdd = toxMagnitude * Math.max(0.25, 1.0 - 0.40 * sellMag);
        }

        double rawBidTicks = reservationTicks - (glftBaseHalfSpread + bidToxAdd);
        double rawAskTicks = reservationTicks + (glftBaseHalfSpread + askToxAdd);

        // Asymmetric fixed-point tick quantization (floor bid, ceil ask)
        long bidTicks = FixedPoint.quantizeBidTicks(rawBidTicks);
        long askTicks = FixedPoint.quantizeAskTicks(rawAskTicks);
        if (askTicks <= bidTicks) {
            long center = Math.round(reservationTicks);
            bidTicks = center - 1L;
            askTicks = center + 1L;
        }

        // Dynamic clip sizing: taper size on side accumulating risk, boost slightly on risk-reducing side
        long baseLots = Math.max(1L, Math.round(baseClipLots * arm.baseSizeFraction()));
        double buySizeScale = (qNorm > 0.0) ? Math.max(0.15, 1.0 - 0.85 * qNorm) : Math.min(1.35, 1.0 - 0.30 * qNorm);
        double sellSizeScale = (qNorm < 0.0) ? Math.max(0.15, 1.0 + 0.85 * qNorm) : Math.min(1.35, 1.0 + 0.30 * qNorm);

        out.bidTicks = bidTicks;
        out.askTicks = askTicks;
        out.bidLots = Math.max(1L, Math.round(baseLots * buySizeScale));
        out.askLots = Math.max(1L, Math.round(baseLots * sellSizeScale));
        out.reservationPriceTicks = reservationTicks;
        out.rawHalfSpreadTicks = 0.5 * ((rawAskTicks - rawBidTicks));
    }
}
