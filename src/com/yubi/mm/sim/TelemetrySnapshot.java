package com.yubi.mm.sim;

/**
 * Conflated Off-Thread Telemetry Snapshot.
 *
 * Architectural Pattern (Zero Hot-Path String/JSON Serialization):
 * The trading loop writes primitive numbers into a snapshot struct only at conflated intervals
 * (e.g., 25 Hz in live UI mode), and a separate background HTTP/SSE thread serializes it to JSON.
 * This completely eliminates observer-effect GC pauses on the market-making thread.
 */
public final class TelemetrySnapshot {

    public long tickIndex;
    public long timestampMs;
    public String scenarioName = "FULL_TOURNAMENT";

    // Prices (in dollars)
    public double trueFundamentalPrice;
    public double midPrice;
    public double microPrice;
    public double reservationPrice;
    public double agentBidPrice;
    public long agentBidLots;
    public double agentAskPrice;
    public long agentAskLots;

    // Inventory & Risk Shield
    public long inventoryLots;
    public long maxPositionLots;
    public String shieldState = "NORMAL";
    public long shieldInterventions;
    public long haltCount;

    // PnL Attribution & Head-to-Head Leaderboard (in dollars)
    public double agentTotalPnl;
    public double spreadCapturePnl;
    public double inventoryDriftPnl;
    public double netFeesRebates;
    public double maxDrawdown;
    public double sharpeRatio;
    public long totalFills;
    public long totalVolumeLots;

    public double pureAsRivalPnl;
    public long pureAsInventory;
    public double naiveRivalPnl;
    public long naiveInventory;
    public double sniperPnl;
    public double spooferPnl;
    public double predatorPnl;

    // Perception & Bayesian HMM Belief State
    public double probBenign;
    public double probToxic;
    public double probSpoof;
    public double vpin;
    public double hawkesRatio;
    public double ofi;
    public double spoofScore;
    public double ewmaMarkoutTicks;

    // System 2 EXP3 Bandit
    public String activeArmName = "BALANCED_GLFT";
    public final double[] armProbabilities = new double[4];

    // Top-6 L2 Order Book Depth
    public int bidDepthCount;
    public final double[] bidDepthPrices = new double[6];
    public final long[] bidDepthLots = new long[6];
    public int askDepthCount;
    public final double[] askDepthPrices = new double[6];
    public final long[] askDepthLots = new long[6];

    // Latency Metrics (nanoseconds)
    public long latencyP50Ns;
    public long latencyP99Ns;
    public long latencyP999Ns;

    public String toJson() {
        StringBuilder sb = new StringBuilder(1536);
        sb.append('{');
        appendNum(sb, "tick", tickIndex).append(',');
        appendNum(sb, "timestampMs", timestampMs).append(',');
        appendStr(sb, "scenario", scenarioName).append(',');

        appendDbl(sb, "truePrice", trueFundamentalPrice).append(',');
        appendDbl(sb, "midPrice", midPrice).append(',');
        appendDbl(sb, "microPrice", microPrice).append(',');
        appendDbl(sb, "reservationPrice", reservationPrice).append(',');
        appendDbl(sb, "agentBidPrice", agentBidPrice).append(',');
        appendNum(sb, "agentBidLots", agentBidLots).append(',');
        appendDbl(sb, "agentAskPrice", agentAskPrice).append(',');
        appendNum(sb, "agentAskLots", agentAskLots).append(',');

        appendNum(sb, "inventoryLots", inventoryLots).append(',');
        appendNum(sb, "maxPositionLots", maxPositionLots).append(',');
        appendStr(sb, "shieldState", shieldState).append(',');
        appendNum(sb, "shieldInterventions", shieldInterventions).append(',');
        appendNum(sb, "haltCount", haltCount).append(',');

        appendDbl(sb, "agentTotalPnl", agentTotalPnl).append(',');
        appendDbl(sb, "spreadCapturePnl", spreadCapturePnl).append(',');
        appendDbl(sb, "inventoryDriftPnl", inventoryDriftPnl).append(',');
        appendDbl(sb, "netFeesRebates", netFeesRebates).append(',');
        appendDbl(sb, "maxDrawdown", maxDrawdown).append(',');
        appendDbl(sb, "sharpeRatio", sharpeRatio).append(',');
        appendNum(sb, "totalFills", totalFills).append(',');
        appendNum(sb, "totalVolumeLots", totalVolumeLots).append(',');

        appendDbl(sb, "pureAsRivalPnl", pureAsRivalPnl).append(',');
        appendNum(sb, "pureAsInventory", pureAsInventory).append(',');
        appendDbl(sb, "naiveRivalPnl", naiveRivalPnl).append(',');
        appendNum(sb, "naiveInventory", naiveInventory).append(',');
        appendDbl(sb, "sniperPnl", sniperPnl).append(',');
        appendDbl(sb, "spooferPnl", spooferPnl).append(',');
        appendDbl(sb, "predatorPnl", predatorPnl).append(',');

        appendDbl(sb, "probBenign", probBenign).append(',');
        appendDbl(sb, "probToxic", probToxic).append(',');
        appendDbl(sb, "probSpoof", probSpoof).append(',');
        appendDbl(sb, "vpin", vpin).append(',');
        appendDbl(sb, "hawkesRatio", hawkesRatio).append(',');
        appendDbl(sb, "ofi", ofi).append(',');
        appendDbl(sb, "spoofScore", spoofScore).append(',');
        appendDbl(sb, "ewmaMarkoutTicks", ewmaMarkoutTicks).append(',');

        appendStr(sb, "activeArmName", activeArmName).append(',');
        sb.append("\"armProbabilities\":[");
        for (int i = 0; i < armProbabilities.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(fmt4(armProbabilities[i]));
        }
        sb.append("],");

        sb.append("\"bids\":[");
        for (int i = 0; i < bidDepthCount; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"price\":").append(fmt2(bidDepthPrices[i]))
              .append(",\"lots\":").append(bidDepthLots[i]).append('}');
        }
        sb.append("],\"asks\":[");
        for (int i = 0; i < askDepthCount; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"price\":").append(fmt2(askDepthPrices[i]))
              .append(",\"lots\":").append(askDepthLots[i]).append('}');
        }
        sb.append("],");

        appendNum(sb, "latencyP50Ns", latencyP50Ns).append(',');
        appendNum(sb, "latencyP99Ns", latencyP99Ns).append(',');
        appendNum(sb, "latencyP999Ns", latencyP999Ns);

        sb.append('}');
        return sb.toString();
    }

    private static StringBuilder appendStr(StringBuilder sb, String k, String v) {
        return sb.append('"').append(k).append("\":\"").append(v).append('"');
    }

    private static StringBuilder appendNum(StringBuilder sb, String k, long v) {
        return sb.append('"').append(k).append("\":").append(v);
    }

    private static StringBuilder appendDbl(StringBuilder sb, String k, double v) {
        double safe = (Double.isNaN(v) || Double.isInfinite(v)) ? 0.0 : v;
        return sb.append('"').append(k).append("\":").append(fmt4(safe));
    }

    private static String fmt2(double v) {
        return String.format(java.util.Locale.ROOT, "%.2f", v);
    }

    private static String fmt4(double v) {
        return String.format(java.util.Locale.ROOT, "%.4f", v);
    }
}
