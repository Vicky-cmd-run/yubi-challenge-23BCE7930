package com.yubi.mm.sim;

import java.util.Arrays;
import java.util.Locale;

/**
 * Multi-seed robustness sweep. Reports distributions (median, worst case, win-rate) rather than a
 * single hand-picked seed, so results cannot be cherry-picked.
 *
 * Seed discipline: strategy constants were tuned ONLY on DEV_SEEDS. HELD_OUT_SEEDS were never used
 * for tuning and are the numbers quoted in SUBMISSION.md.
 */
public final class RobustnessSweep {

    public static final long[] DEV_SEEDS = seeds(1L, 10);
    public static final long[] HELD_OUT_SEEDS = seeds(1001L, 30);

    private RobustnessSweep() {}

    private static long[] seeds(long start, int n) {
        long[] s = new long[n];
        for (int i = 0; i < n; i++) {
            s[i] = start + i;
        }
        return s;
    }

    public record Summary(
            String scenario,
            int seeds,
            double medianOurs,
            double medianPureAs,
            double medianNaive,
            double worstOurs,
            double worstPureAs,
            double worstNaive,
            double winRateVsPureAs,
            double winRateVsNaive,
            double profitableRate,
            boolean allInvariantsHeld) {}

    public static Summary run(TournamentSimulator sim, TournamentSimulator.ScenarioConfig base, long[] seedSet) {
        int n = seedSet.length;
        double[] ours = new double[n];
        double[] pure = new double[n];
        double[] naive = new double[n];
        boolean invariants = true;
        int winPure = 0;
        int winNaive = 0;
        int profitable = 0;

        for (int i = 0; i < n; i++) {
            TournamentSimulator.ScenarioConfig cfg = new TournamentSimulator.ScenarioConfig(
                    base.name(), base.totalTicks(), base.baseVolTicks(), base.jumpProb(), base.maxJumpTicks(),
                    base.noiseTradeIntensity(), base.sniperProb(), base.spoofProb(), base.predatorProb(), seedSet[i]);
            TournamentSimulator.BenchmarkResult r = sim.runScenarioHeadless(cfg, false);
            ours[i] = r.ourPnlDollars();
            pure[i] = r.pureAsPnlDollars();
            naive[i] = r.naiveMmPnlDollars();
            invariants &= r.allInvariantsHeld();
            if (ours[i] > pure[i]) winPure++;
            if (ours[i] > naive[i]) winNaive++;
            if (ours[i] > 0.0) profitable++;
        }
        return new Summary(
                base.name(), n,
                median(ours), median(pure), median(naive),
                min(ours), min(pure), min(naive),
                (double) winPure / n, (double) winNaive / n, (double) profitable / n,
                invariants);
    }

    private static double median(double[] v) {
        double[] c = v.clone();
        Arrays.sort(c);
        int m = c.length / 2;
        return c.length % 2 == 1 ? c[m] : 0.5 * (c[m - 1] + c[m]);
    }

    private static double min(double[] v) {
        double m = Double.POSITIVE_INFINITY;
        for (double d : v) {
            m = Math.min(m, d);
        }
        return m;
    }

    public static void printHeader(String title) {
        System.out.println(title);
        System.out.printf(Locale.ROOT,
                "%-28s | %9s %9s %9s | %9s %9s %9s | %7s %7s %7s | %5s%n",
                "SCENARIO", "MED-OURS", "MED-AS", "MED-NAIVE", "WST-OURS", "WST-AS", "WST-NAIVE",
                "WIN/AS", "WIN/NV", "PROFIT", "INVAR");
    }

    public static void printRow(Summary s) {
        System.out.printf(Locale.ROOT,
                "%-28s | %+9.1f %+9.1f %+9.1f | %+9.1f %+9.1f %+9.1f | %6.0f%% %6.0f%% %6.0f%% | %5s%n",
                s.scenario(), s.medianOurs(), s.medianPureAs(), s.medianNaive(),
                s.worstOurs(), s.worstPureAs(), s.worstNaive(),
                s.winRateVsPureAs() * 100, s.winRateVsNaive() * 100, s.profitableRate() * 100,
                s.allInvariantsHeld() ? "PASS" : "FAIL");
    }
}
