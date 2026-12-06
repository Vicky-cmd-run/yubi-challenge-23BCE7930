package com.yubi.mm.sim;

import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Merton Jump-Diffusion + 2-State Markov Volatility Clustering Fundamental Value Process.
 *
 * Models:
 *   dV_t = kappa_mr * (V_anchor - V_t) + sigma(state_t) * Z_t + J_t * N_t
 *
 * Crucially separates:
 * - `trueFundamentalTicks`: Instantaneous latent value observed early by Informed Latency Snipers.
 * - `publicPerceivedTicks`: Exponentially lagged public consensus observed by slow background providers.
 *   This endogenous information lag creates genuine adverse selection (Glosten-Milgrom dynamics)!
 */
public final class MertonJumpDiffusionProcess {

    private final long minTicks;
    private final long maxTicks;
    private final long anchorTicks;
    private SplittableRandom rng;

    private double trueValueTicks;
    private double publicValueTicks;
    private boolean highVolCluster = false;

    // Thread-safe live injection accumulator for the Interactive React War-Room Console
    private final AtomicLong pendingInjectedJumpTicks = new AtomicLong(0L);

    public MertonJumpDiffusionProcess(long minTicks, long maxTicks, long initialTicks, long seed) {
        this.minTicks = minTicks + 100L;
        this.maxTicks = maxTicks - 100L;
        this.anchorTicks = initialTicks;
        this.rng = new SplittableRandom(seed);
        this.trueValueTicks = initialTicks;
        this.publicValueTicks = initialTicks;
    }

    public void reset(long initialTicks, long seed) {
        this.rng = new SplittableRandom(seed);
        this.trueValueTicks = initialTicks;
        this.publicValueTicks = initialTicks;
        this.highVolCluster = false;
        this.pendingInjectedJumpTicks.set(0L);
    }

    /**
     * Live War-Room Hook: Injects an immediate price shock (e.g., -50 ticks Flash Crash or +35 ticks News Spike).
     */
    public void injectShockTicks(long deltaTicks) {
        pendingInjectedJumpTicks.addAndGet(deltaTicks);
    }

    public void step(double baseVolTicks, double jumpProb, double maxJumpTicks, double meanReversionKappa) {
        // 1. 2-State Markov Volatility Clustering transition
        if (highVolCluster) {
            if (rng.nextDouble() < 0.05) {
                highVolCluster = false;
            }
        } else {
            if (rng.nextDouble() < 0.02) {
                highVolCluster = true;
            }
        }
        double effectiveSigma = highVolCluster ? (baseVolTicks * 2.1) : baseVolTicks;

        // 2. Mean-reverting diffusion increment (Box-Muller free fast normal approx or Gaussian)
        double gaussian = rng.nextGaussian();
        double drift = meanReversionKappa * (anchorTicks - trueValueTicks);
        double jump = 0.0;

        // 3. Merton Poisson News Jump
        if (rng.nextDouble() < jumpProb) {
            double sign = rng.nextBoolean() ? 1.0 : -1.0;
            jump = sign * (0.4 * maxJumpTicks + 0.6 * maxJumpTicks * rng.nextDouble());
        }

        // 4. Consume any manual live shock injected from the React War-Room
        long manualShock = pendingInjectedJumpTicks.getAndSet(0L);

        trueValueTicks = clamp(trueValueTicks + drift + effectiveSigma * gaussian + jump + manualShock, minTicks, maxTicks);

        // Public consensus lags true value with exponential smoothing -> realistic sniper alpha window!
        publicValueTicks = clamp(publicValueTicks + 0.22 * (trueValueTicks - publicValueTicks), minTicks, maxTicks);
    }

    public long trueFundamentalTicks() {
        return Math.round(trueValueTicks);
    }

    public long publicPerceivedTicks() {
        return Math.round(publicValueTicks);
    }

    public boolean isHighVolCluster() {
        return highVolCluster;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
