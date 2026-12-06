package com.yubi.mm.strategy;

import java.util.Arrays;
import java.util.SplittableRandom;

/**
 * System 2 Slow Meta-Cognitive Controller: Discounted EXP3 Adversarial Multi-Armed Bandit.
 *
 * Why Discounted EXP3?
 * - Unlike UCB1 (which assumes stationary IID stochastic rewards), EXP3 (Auer et al., 2002) achieves
 *   sub-linear regret against *adaptive adversarial opponents* in head-to-head tournaments!
 * - Adding an exponential discount factor (`discountGamma < 1.0`) prevents weight lock-in when the
 *   market abruptly transitions from calm retail noise to sniper sweeps and back.
 * - Driven strictly by realized short-horizon Post-Fill Markout PnL (zero hardcoded opponent lookup tables!).
 */
public final class DiscountedExp3Bandit {

    public record ArmProfile(
            String name,
            double riskAversionGamma,
            double arrivalKappa,
            double toxicityAlpha,
            double baseSizeFraction) {}

    public static final ArmProfile[] ARMS = {
        new ArmProfile("TIGHT_HARVEST",     0.045, 1.65, 1.15, 1.00),
        new ArmProfile("BALANCED_GLFT",     0.100, 1.20, 1.75, 1.00),
        new ArmProfile("INVENTORY_UNWIND",  0.250, 1.00, 2.15, 0.85),
        new ArmProfile("TOXIC_FORTRESS",    0.180, 0.65, 3.40, 0.55)
    };

    private static final int NUM_ARMS = ARMS.length;
    private static final double EXPLORATION_ETA = 0.12;
    private static final double DISCOUNT_FACTOR = 0.985;
    private static final double LEARNING_RATE = 0.18;
    private static final double MAX_LOG_WEIGHT = 12.0;

    private final double[] logWeights = new double[NUM_ARMS];
    private final double[] probabilities = new double[NUM_ARMS];
    private final long[] pullCounts = new long[NUM_ARMS];
    private final double[] cumulativeReward = new double[NUM_ARMS];

    private SplittableRandom rng;
    private int currentArmIdx = 1; // Start in BALANCED_GLFT
    private long ticksUntilResample = 0L;
    private static final long RESAMPLE_EPOCH_TICKS = 20L;

    public DiscountedExp3Bandit(long seed) {
        this.rng = new SplittableRandom(seed);
        reset(seed);
    }

    public void reset(long seed) {
        this.rng = new SplittableRandom(seed);
        Arrays.fill(logWeights, 0.0);
        Arrays.fill(probabilities, 1.0 / NUM_ARMS);
        Arrays.fill(pullCounts, 0L);
        Arrays.fill(cumulativeReward, 0.0);
        this.currentArmIdx = 1;
        this.ticksUntilResample = 0L;
    }

    /**
     * Selects active hyperparameter profile for the next epoch using EXP3 mixed distribution,
     * biased smoothly by the Bayesian HMM regime posterior when danger spikes.
     */
    public int selectArmForTick(double probToxic, double probSpoof) {
        // Immediate tactical override to TOXIC_FORTRESS during acute toxic sweeps (>75% belief)
        if (probToxic >= 0.75) {
            currentArmIdx = 3;
            return currentArmIdx;
        }
        if (ticksUntilResample > 0L) {
            ticksUntilResample--;
            return currentArmIdx;
        }
        ticksUntilResample = RESAMPLE_EPOCH_TICKS;
        recomputeProbabilities();

        // Belief-conditioned gating: avoid random exploration into 55%-size TOXIC_FORTRESS when market is clearly calm
        boolean calmRegime = (probToxic < 0.18 && probSpoof < 0.20);
        int maxArm = calmRegime ? (NUM_ARMS - 1) : NUM_ARMS;
        double norm = 0.0;
        for (int i = 0; i < maxArm; i++) {
            norm += probabilities[i];
        }

        double u = rng.nextDouble() * norm;
        double cdf = 0.0;
        int chosen = maxArm - 1;
        for (int i = 0; i < maxArm; i++) {
            cdf += probabilities[i];
            if (u <= cdf) {
                chosen = i;
                break;
            }
        }
        currentArmIdx = chosen;
        pullCounts[chosen]++;
        return currentArmIdx;
    }

    /**
     * Updates arm weights from realized post-fill markout PnL (in ticks).
     */
    public void onMarkoutFeedback(int armIdx, double markoutTicks, long qtyLots) {
        if (armIdx < 0 || armIdx >= NUM_ARMS) {
            return;
        }
        recomputeProbabilities();

        // Squash markout ticks into bounded [-1.0, +1.0] reward via tanh for numerical stability
        double volumeWeight = Math.min(2.0, Math.max(0.5, qtyLots / 15.0));
        double boundedReward = Math.tanh((markoutTicks / 3.0) * volumeWeight);
        cumulativeReward[armIdx] += boundedReward;

        // Discount all log-weights slightly (non-stationary forgetting)
        for (int i = 0; i < NUM_ARMS; i++) {
            logWeights[i] *= DISCOUNT_FACTOR;
        }

        // Importance-weighted unbiased EXP3 estimator: r_hat = reward / p(arm)
        double p = Math.max(EXPLORATION_ETA / NUM_ARMS, probabilities[armIdx]);
        double importanceAdjustedReward = boundedReward / p;
        logWeights[armIdx] = clamp(logWeights[armIdx] + LEARNING_RATE * importanceAdjustedReward, -MAX_LOG_WEIGHT, MAX_LOG_WEIGHT);

        recomputeProbabilities();
    }

    private void recomputeProbabilities() {
        double maxW = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < NUM_ARMS; i++) {
            if (logWeights[i] > maxW) {
                maxW = logWeights[i];
            }
        }
        double sumExp = 0.0;
        for (int i = 0; i < NUM_ARMS; i++) {
            probabilities[i] = Math.exp(logWeights[i] - maxW);
            sumExp += probabilities[i];
        }
        double uniformShare = EXPLORATION_ETA / NUM_ARMS;
        double exploitShare = 1.0 - EXPLORATION_ETA;
        for (int i = 0; i < NUM_ARMS; i++) {
            probabilities[i] = exploitShare * (probabilities[i] / sumExp) + uniformShare;
        }
    }

    public ArmProfile armProfile(int idx) {
        return ARMS[idx];
    }

    public int currentArmIdx() {
        return currentArmIdx;
    }

    public double armProbability(int idx) {
        return probabilities[idx];
    }

    public int numArms() {
        return NUM_ARMS;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
