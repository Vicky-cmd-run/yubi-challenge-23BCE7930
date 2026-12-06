package com.yubi.mm;

import com.yubi.mm.agent.MarketMakerAgent;
import com.yubi.mm.core.FixedPoint;
import com.yubi.mm.gateway.WebSocketTournamentAdapter;
import com.yubi.mm.lob.LimitOrderBook;
import com.yubi.mm.server.WarRoomHttpServer;
import com.yubi.mm.sim.RobustnessSweep;
import com.yubi.mm.sim.TournamentSimulator;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;

/**
 * Entrypoint for Yubi Problem 3: Adversarial Market-Making Agent.
 *
 * Modes:
 * 1. Default Headless Benchmark Mode (`java -jar target/yubi-mm-agent.jar`):
 *    - Performs HotSpot C2 JIT Warmup (12,000 ticks)
 *    - Executes all 4 Adversarial & Head-to-Head Tournament Scenarios (36,000 ticks)
 *    - Asserts 100% System Invariant Preservation
 *    - Outputs structured benchmark table + `target/benchmark_summary.json` and exits 0 in <3s.
 *
 * 2. Interactive React War-Room Server (`java -jar target/yubi-mm-agent.jar --serve [--port=8080]`):
 *    - Launches live 25 Hz SSE telemetry server + Interactive Adversarial Attack Console on :8080.
 */
public final class Main {

    public static void main(String[] args) throws Exception {
        boolean serveUi = false;
        boolean sweep = false;
        boolean sweepDevOnly = false;
        int port = 8080;
        String liveWsUrl = null;
        String apiKey = "";
        int participantId = 1;

        for (String arg : args) {
            if ("--serve".equals(arg) || "--ui".equals(arg)) {
                serveUi = true;
            } else if ("--sweep".equals(arg)) {
                sweep = true;
            } else if ("--sweep-dev".equals(arg)) {
                sweepDevOnly = true;
            } else if (arg.startsWith("--port=")) {
                port = Integer.parseInt(arg.substring("--port=".length()));
            } else if (arg.startsWith("--live-ws=")) {
                liveWsUrl = arg.substring("--live-ws=".length());
            } else if (arg.startsWith("--api-key=")) {
                apiKey = arg.substring("--api-key=".length());
            } else if (arg.startsWith("--participant-id=")) {
                participantId = Integer.parseInt(arg.substring("--participant-id=".length()));
            }
        }

        if (liveWsUrl != null && !liveWsUrl.isBlank()) {
            LimitOrderBook shadowBook = new LimitOrderBook(5_000L, 15_000L, 16_384);
            MarketMakerAgent liveAgent = new MarketMakerAgent(
                    participantId,
                    10_000L,
                    18L,
                    80L,
                    FixedPoint.ticksToSubTicks(3_500L),
                    35_000_000L,
                    -1L,
                    System.nanoTime());
            WebSocketTournamentAdapter adapter = new WebSocketTournamentAdapter(liveAgent, shadowBook);
            System.out.println("Connecting MarketMakerAgent (participantId=" + participantId + ") to live venue: " + liveWsUrl);
            adapter.connect(liveWsUrl, apiKey);
            System.out.println("Connected! Streaming live quotes with SimplexSafetyShield active. Press Ctrl+C for safe CANCEL_ALL shutdown.");
            new CountDownLatch(1).await();
            return;
        }

        TournamentSimulator simulator = new TournamentSimulator(20261204L);

        if (sweep || sweepDevOnly) {
            runSweep(simulator, !sweepDevOnly);
            return;
        }

        if (serveUi) {
            WarRoomHttpServer warRoom = new WarRoomHttpServer(port, simulator);
            warRoom.start();
            System.out.println("================================================================================");
            System.out.println("  YUBI ADVERSARIAL MARKET-MAKER | LIVE REACT WAR-ROOM ACTIVE");
            System.out.println("  URL: http://localhost:" + port);
            System.out.println("  Controls: Sniper Burst | Spoof Wall | Flash Crash | Dynamic MaxPos Slider");
            System.out.println("  Press Ctrl+C to stop.");
            System.out.println("================================================================================");
            new CountDownLatch(1).await();
            return;
        }

        runHeadlessBenchmarkSuite(simulator);
    }

    private static void runSweep(TournamentSimulator simulator, boolean includeHeldOut) {
        simulator.runScenarioHeadless(TournamentSimulator.BENCHMARK_SUITE[3], true);
        var suite = TournamentSimulator.BENCHMARK_SUITE;
        com.yubi.mm.sim.RobustnessSweep.printHeader("DEV seeds (used for tuning), n=" + com.yubi.mm.sim.RobustnessSweep.DEV_SEEDS.length);
        for (var cfg : suite) {
            com.yubi.mm.sim.RobustnessSweep.printRow(
                    com.yubi.mm.sim.RobustnessSweep.run(simulator, cfg, com.yubi.mm.sim.RobustnessSweep.DEV_SEEDS));
        }
        if (includeHeldOut) {
            System.out.println();
            com.yubi.mm.sim.RobustnessSweep.printHeader("HELD-OUT seeds (never tuned on), n=" + com.yubi.mm.sim.RobustnessSweep.HELD_OUT_SEEDS.length);
            for (var cfg : suite) {
                com.yubi.mm.sim.RobustnessSweep.printRow(
                        com.yubi.mm.sim.RobustnessSweep.run(simulator, cfg, com.yubi.mm.sim.RobustnessSweep.HELD_OUT_SEEDS));
            }
        }
    }

    private static void runHeadlessBenchmarkSuite(TournamentSimulator simulator) throws Exception {
        long wallStartNs = System.nanoTime();

        System.out.println("================================================================================================================");
        System.out.println("  YUBI ENGINEERING CHALLENGE - PROBLEM 3: ADVERSARIAL MARKET-MAKING AGENT");
        System.out.println("  Architecture: L3 Slab Book | Age-Microprice | 3-State Bayesian HMM | GLFT + EXP3 Bandit | Simplex Shield");
        System.out.println("================================================================================================================");
        System.out.print("  [1/4] Running JVM HotSpot C2 JIT Warmup (12,000 multi-agent ticks)... ");

        simulator.runScenarioHeadless(TournamentSimulator.BENCHMARK_SUITE[3], true);
        System.out.println("DONE");

        long gcCountBefore = totalGcCount();
        long gcTimeMsBefore = totalGcTimeMs();

        System.out.println("  [2/4] Single-Seed Attribution & Latency Telemetry (36,000 multi-agent ticks):");
        System.out.println("----------------------------------------------------------------------------------------------------------------");
        System.out.printf(Locale.ROOT,
                "%-28s | %10s | %10s | %10s | %8s | %7s | %8s | %8s | %6s%n",
                "SCENARIO", "OUR PnL($)", "PURE-AS($)", "NAIVE($)", "MAX-DD", "SHARPE", "p50(ns)", "p99(ns)", "INVAR");
        System.out.println("----------------------------------------------------------------------------------------------------------------");

        List<TournamentSimulator.BenchmarkResult> results = new ArrayList<>();
        boolean allPassed = true;

        for (TournamentSimulator.ScenarioConfig cfg : TournamentSimulator.BENCHMARK_SUITE) {
            TournamentSimulator.BenchmarkResult r = simulator.runScenarioHeadless(cfg, false);
            results.add(r);
            allPassed &= r.allInvariantsHeld();

            System.out.printf(Locale.ROOT,
                    "%-28s | %+10.2f | %+10.2f | %+10.2f | %8.2f | %7.2f | %8d | %8d | %6s%n",
                    r.scenarioName(),
                    r.ourPnlDollars(),
                    r.pureAsPnlDollars(),
                    r.naiveMmPnlDollars(),
                    r.maxDrawdownDollars(),
                    r.sharpeRatio(),
                    r.p50LatencyNs(),
                    r.p99LatencyNs(),
                    r.allInvariantsHeld() ? "PASS" : "FAIL");
        }
        System.out.println("----------------------------------------------------------------------------------------------------------------");

        long gcCollectionsDelta = totalGcCount() - gcCountBefore;
        long gcPauseMsDelta = totalGcTimeMs() - gcTimeMsBefore;

        System.out.println("  [3/4] Held-Out Multi-Seed Robustness Sweep (n=" + RobustnessSweep.HELD_OUT_SEEDS.length + " unseen seeds/scenario = 120 runs):");
        System.out.println("----------------------------------------------------------------------------------------------------------------");
        RobustnessSweep.printHeader("  Untouched Held-Out Evaluation (seeds 1001..1030, never used for parameter tuning):");
        for (TournamentSimulator.ScenarioConfig cfg : TournamentSimulator.BENCHMARK_SUITE) {
            RobustnessSweep.Summary s = RobustnessSweep.run(simulator, cfg, RobustnessSweep.HELD_OUT_SEEDS);
            RobustnessSweep.printRow(s);
            allPassed &= s.allInvariantsHeld();
        }
        System.out.println("----------------------------------------------------------------------------------------------------------------");

        TournamentSimulator.BenchmarkResult tourney = results.get(results.size() - 1);
        double wallElapsedMs = (System.nanoTime() - wallStartNs) / 1_000_000.0;

        System.out.println("  [4/4] Runtime & Safety Telemetry Summary:");
        System.out.printf(Locale.ROOT,
                "    - Tournament Attribution: Total=%+.2f USD (Spread=%+.2f | Carry=%+.2f | Maker Rebates=%+.2f USD)%n",
                tourney.ourPnlDollars(), tourney.spreadCaptureDollars(), tourney.inventoryDriftDollars(), tourney.netRebatesDollars());
        System.out.printf(Locale.ROOT,
                "    - Risk & GC Telemetry:    Max |Inventory|=%d / 80 lots | GC Cycles=%d (%d ms) | All Invariants=%s%n",
                tourney.maxAbsInventory(), gcCollectionsDelta, gcPauseMsDelta, allPassed ? "VERIFIED" : "BREACHED");
        System.out.printf(Locale.ROOT,
                "    - Quote Latency:          p50=%d ns | p99=%d ns | p99.9=%d ns | Total Suite Wall Time=%.1f ms%n",
                tourney.p50LatencyNs(), tourney.p99LatencyNs(), tourney.p999LatencyNs(), wallElapsedMs);
        System.out.println("    - Tip: Run `make ui` (or pass `--serve`) to launch the Live Execution Desk at http://localhost:8080");
        System.out.println("================================================================================================================");

        writeSummaryJson(results, wallElapsedMs);

        if (!allPassed) {
            System.err.println("FATAL: System invariant check failed during benchmark suite!");
            System.exit(1);
        }
    }

    private static void writeSummaryJson(List<TournamentSimulator.BenchmarkResult> results, double wallMs) throws Exception {
        Path outDir = Path.of("target");
        Files.createDirectories(outDir);
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\n  \"wallElapsedMs\": ").append(String.format(Locale.ROOT, "%.2f", wallMs)).append(",\n  \"scenarios\": [\n");
        for (int i = 0; i < results.size(); i++) {
            var r = results.get(i);
            if (i > 0) sb.append(",\n");
            sb.append("    {")
              .append("\"name\":\"").append(r.scenarioName()).append("\",")
              .append("\"ourPnl\":").append(String.format(Locale.ROOT, "%.2f", r.ourPnlDollars())).append(',')
              .append("\"spreadCapture\":").append(String.format(Locale.ROOT, "%.2f", r.spreadCaptureDollars())).append(',')
              .append("\"inventoryDrift\":").append(String.format(Locale.ROOT, "%.2f", r.inventoryDriftDollars())).append(',')
              .append("\"pureAsPnl\":").append(String.format(Locale.ROOT, "%.2f", r.pureAsPnlDollars())).append(',')
              .append("\"naiveMmPnl\":").append(String.format(Locale.ROOT, "%.2f", r.naiveMmPnlDollars())).append(',')
              .append("\"maxDrawdown\":").append(String.format(Locale.ROOT, "%.2f", r.maxDrawdownDollars())).append(',')
              .append("\"sharpe\":").append(String.format(Locale.ROOT, "%.2f", r.sharpeRatio())).append(',')
              .append("\"p50Ns\":").append(r.p50LatencyNs()).append(',')
              .append("\"p99Ns\":").append(r.p99LatencyNs()).append(',')
              .append("\"p999Ns\":").append(r.p999LatencyNs()).append(',')
              .append("\"invariantsHeld\":").append(r.allInvariantsHeld())
              .append('}');
        }
        sb.append("\n  ]\n}\n");
        Files.writeString(outDir.resolve("benchmark_summary.json"), sb.toString(), StandardCharsets.UTF_8);
    }

    private static long totalGcCount() {
        long sum = 0L;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long c = gc.getCollectionCount();
            if (c > 0) sum += c;
        }
        return sum;
    }

    private static long totalGcTimeMs() {
        long sum = 0L;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            long t = gc.getCollectionTime();
            if (t > 0) sum += t;
        }
        return sum;
    }
}
