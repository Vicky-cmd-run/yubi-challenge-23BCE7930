package com.yubi.mm.signals;

/**
 * Online 3-State Hidden Markov Model (HMM) Belief Filter.
 *
 * Maintains a normalized Bayesian posterior belief vector over hidden market regimes:
 * - State 0 (BENIGN):             Noise / liquidity-motivated mean-reverting order flow
 * - State 1 (TOXIC_SWEEP):        Informed sniper / directional momentum burst (adverse selection threat)
 * - State 2 (SPOOF_MANIPULATION): Ephemeral order-book layering / momentum ignition attack
 *
 * Runs exact Chapman-Kolmogorov prediction + log-sum-exp stabilized Bayes update in O(1) time
 * with ZERO heap allocations per tick.
 */
public final class BayesianRegimeFilter {

    public static final int STATE_BENIGN = 0;
    public static final int STATE_TOXIC = 1;
    public static final int STATE_SPOOF = 2;
    public static final int NUM_STATES = 3;

    // Row-stochastic Markov transition matrix T[from][to] capturing regime persistence
    private static final double[][] TRANSITION = {
        {0.94, 0.04, 0.02}, // From BENIGN
        {0.10, 0.87, 0.03}, // From TOXIC_SWEEP
        {0.12, 0.06, 0.82}  // From SPOOF_MANIPULATION
    };

    private final double[] posterior = new double[] {0.85, 0.10, 0.05};
    private final double[] predicted = new double[NUM_STATES];
    private final double[] logLik = new double[NUM_STATES];

    public void reset() {
        posterior[STATE_BENIGN] = 0.85;
        posterior[STATE_TOXIC] = 0.10;
        posterior[STATE_SPOOF] = 0.05;
    }

    /**
     * Updates the hidden regime belief state given latest sensor observations.
     *
     * @param vpin               Volume-synchronized probability of informed trading in [0, 1]
     * @param hawkesRatio        Self-exciting arrival intensity relative to baseline (>= 1.0)
     * @param absOfi             Magnitude of normalized Order Flow Imbalance in [0, 1]
     * @param spoofSuspicion     Age-weighted cancel/imbalance spoof score in [0, 1]
     * @param ewmaMarkoutTicks   Recent realized post-fill markout (negative = being sniped!)
     */
    public void update(
            double vpin,
            double hawkesRatio,
            double absOfi,
            double spoofSuspicion,
            double ewmaMarkoutTicks) {

        // Step 1: Chapman-Kolmogorov Prior Prediction: predicted[j] = sum_i posterior[i] * T[i][j]
        for (int j = 0; j < NUM_STATES; j++) {
            double sum = 0.0;
            for (int i = 0; i < NUM_STATES; i++) {
                sum += posterior[i] * TRANSITION[i][j];
            }
            predicted[j] = Math.max(1e-9, sum);
        }

        // Normalize excitation into [0, 1] scale
        double burstFeature = clamp((hawkesRatio - 1.0) / 4.0, 0.0, 1.0);
        double negativeMarkoutPenalty = clamp(-ewmaMarkoutTicks / 4.0, 0.0, 1.0);
        double toxicityEvidence = clamp(
                0.35 * vpin + 0.30 * burstFeature + 0.20 * absOfi + 0.15 * negativeMarkoutPenalty,
                0.0,
                1.0);

        // Step 2: Gaussian Generative Emission Log-Likelihoods per Regime
        // BENIGN expects low toxicityEvidence (~0.20) and low spoofSuspicion (~0.10)
        logLik[STATE_BENIGN] =
                gaussianLogKernel(toxicityEvidence, 0.20, 0.18)
                + gaussianLogKernel(spoofSuspicion, 0.10, 0.16);

        // TOXIC_SWEEP expects high toxicityEvidence (~0.75), elevated VPIN/Hawkes/negative markouts
        logLik[STATE_TOXIC] =
                gaussianLogKernel(toxicityEvidence, 0.76, 0.20)
                + gaussianLogKernel(spoofSuspicion, 0.25, 0.30);

        // SPOOF_MANIPULATION expects high spoofSuspicion (~0.72) with moderate trade execution
        logLik[STATE_SPOOF] =
                gaussianLogKernel(toxicityEvidence, 0.38, 0.28)
                + gaussianLogKernel(spoofSuspicion, 0.72, 0.18);

        // Step 3: Numerically-stable Log-Sum-Exp Bayes Rule Posterior Update
        double maxLog = Double.NEGATIVE_INFINITY;
        for (int j = 0; j < NUM_STATES; j++) {
            logLik[j] += Math.log(predicted[j]);
            if (logLik[j] > maxLog) {
                maxLog = logLik[j];
            }
        }

        double normSum = 0.0;
        for (int j = 0; j < NUM_STATES; j++) {
            posterior[j] = Math.exp(logLik[j] - maxLog);
            normSum += posterior[j];
        }
        for (int j = 0; j < NUM_STATES; j++) {
            posterior[j] /= normSum;
        }
    }

    private static double gaussianLogKernel(double x, double mean, double std) {
        double z = (x - mean) / std;
        return -0.5 * z * z;
    }

    public double probBenign() {
        return posterior[STATE_BENIGN];
    }

    public double probToxicSweep() {
        return posterior[STATE_TOXIC];
    }

    public double probSpoof() {
        return posterior[STATE_SPOOF];
    }

    public double adversarialThreatProb() {
        return posterior[STATE_TOXIC] + posterior[STATE_SPOOF];
    }

    public int mostLikelyState() {
        if (posterior[STATE_TOXIC] >= posterior[STATE_BENIGN] && posterior[STATE_TOXIC] >= posterior[STATE_SPOOF]) {
            return STATE_TOXIC;
        }
        if (posterior[STATE_SPOOF] >= posterior[STATE_BENIGN] && posterior[STATE_SPOOF] >= posterior[STATE_TOXIC]) {
            return STATE_SPOOF;
        }
        return STATE_BENIGN;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
