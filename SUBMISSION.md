**Submission Header:** Problem 3 – Adversarial Market-Making Agent
**Candidate Name:** VIGNESH G A
**Institution & Roll Identifier:** VIT | 23BCE7930
**GitHub Repository Link:** https://github.com/Vicky-cmd-run/yubi-challenge-23BCE7930
**Target Commit Hash:** dc732ebc4bdc9bf6821fc979c3d05a9cde7663a8

### 1. Problem Definition
Market makers quote continuous two-sided liquidity to earn bid-ask spreads while facing **inventory drift** and **adverse selection** (informed snipers sweeping stale quotes ahead of price jumps, plus spoofers distorting book depth). We engineer a deterministic, allocation-bounded Java 21 agent that harvests spread while strictly preserving exposure and accounting invariants across unseen regimes.

### 2. Solution Approach with Use Case
1. **L3 Matching (`O(1)`):** Events route via `ZeroGcRingBuffer` into a slab-allocated FIFO `LimitOrderBook` tracking order age.
2. **Perception & Belief:** Incremental sensors compute VPIN, OFI, Hawkes intensity, and age-discounted microprice, driving an online **3-State Bayesian HMM** over $[P(\text{Benign}), P(\text{Toxic}), P(\text{Spoof})]$.
3. **Dual-Process Policy:** **System 1** computes skewed GLFT quotes in `<1 µs`; **System 2** runs a belief-gated **Discounted EXP3 Bandit** tuning arms online from 15ms markouts.
4. **Shield & Gateway:** `SimplexSafetyShield` enforces hard invariants; `WebSocketTournamentAdapter` provides a modular JDK 21 live venue port.
- **Trade-Off:** Toxicity shields cede ~30% calm-market upside to unshielded AS (`+$23.4` vs `+$34.0` median) to eliminate `-3,000+ USD` tail wipeouts under toxic shocks.

### 3. User Interface Design
An embedded JDK `HttpServer` streams 25 Hz SSE snapshots to a **React 18 + TypeScript Execution Desk** (`--serve`, Light/Dark modes) with an L2 DOM ladder, PnL/Quote-Band charts, HMM/EXP3 meters, activity log, and live Sniper, Spoof, Crash, and `MaxPos` controls.

### 4. System Architecture & Technical Approach
- **Formulation:**
  - *Anti-Spoof Anchor:* $\hat{s}_t = (1 - p_{\text{spoof}})s^{\text{age}}_t + p_{\text{spoof}} s^{\text{mid}}_t$, discounting top-book volume by $1 - e^{-\Delta t / 25\text{ms}}$.
  - *Skew & Asymmetric Spread:* $r_t = \hat{s}_t - q\gamma\sigma_t^2 - c(q/Q_{\max})^3\sigma_t + \text{drift}_{\text{informed}}$, with signed Hawkes pressure $(\lambda^+ - \lambda^-)$ widening the attacked side.
- **Data Structures:** Structure-of-Arrays `OrderSlotPool` + dense tick ladder + Fibonacci-hashed `Long2IntOpenHashMap` using **Knuth Algorithm R backward-shift deletion** (zero tombstones across millions of cancels). Cash/fees use exact `long` sub-ticks (`10,000 sub-ticks = $0.01`), avoiding `BigDecimal` allocations and float drift.

### 5. Invariants, Concurrency & Edge Conditions
- **Single-Writer Determinism:** Sequential state-machine execution guarantees zero lock contention and bit-for-bit replay parity.
- **Verified Invariants (`tests/`):** (1) *Positive Spread & Post-Only Collar:* $P_{\text{bid}} < P_{\text{ask}}$, zero BBO crosses or wash-trades (`STP_CANCEL_RESTING`); (2) *Worst-Case Ceiling:* $|q_t + q^{\text{working}}_t + q^{\text{new}}_t| \le Q_{\max}$; (3) *Conservation:* $\text{Cash} + q_t S_t \equiv \text{Equity}_t$ (`Math.addExact`); (4) *4-State Simplex Breaker:* `NORMAL -> DEFENSIVE -> HALT -> PROBATION_REENTRY`; (5) *Hot-Path Allocation Bound:* `<4 B/tick` verified via `ThreadMXBean` over 10k ticks.
- **Edge Cases:** Deterministic `jqwik` suites fuzz 37,500+ adversarial ticks across flash crashes, 2ms spoof traps, partial shadow-book fills, and limit changes.

### 6. Empirical Benchmarks & Performance Metrics
*Setup: Java 21 (`-Xms256m -Xmx256m -XX:+AlwaysPreTouch -XX:+UseG1GC`) on ARM64, 12k-tick C2 warmup, Merton Jump-Diffusion + Markov volatility, $S_0=\$100$, $Q_{\max}=80$, `-1 bps` maker rebate. Parameters tuned strictly on `DEV_SEEDS` (`1..10`); reported across **`n=30` untouched `HELD_OUT_SEEDS` (`1001..1030`, 120 unseen runs / 1.08M ticks)**:*

| Scenario (30 Held-Out Seeds) | Med Ours | Med AS | Med Naive | Worst Ours | Worst AS | Win vs AS | Profit % |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Calm Mean-Reverting (8k) | +\$23.4 | +\$34.0 | +\$27.0 | -\$16.0 | -\$166.9 | 33% | 90% |
| Toxic Sniper Shocks (8k) | **+\$133.4** | -\$249.0 | -\$317.2 | **+\$4.5** | -\$3,565.0 | **97%** | **100%** |
| Spoof Ignition (8k) | **+\$267.9** | -\$261.3 | -\$297.1 | **+\$37.5** | -\$1,404.5 | **100%** | **100%** |
| **6-Agent Tournament (12k)** | **+\$273.9** | -\$274.6 | -\$327.3 | **+\$10.8** | -\$3,428.6 | **97%** | **100%** |

*Runtime Telemetry:* Quote decision latency **`p50 = 125 ns`**, **`p99 = 417 ns`**, **`p99.9 = 2.92 µs`**; **`0` GC cycles (`0 ms`)** measured via `GarbageCollectorMXBean`; full 1.12M-tick suite completes in `~470 ms` (`100%` invariants passed).

### 7. Trade-Off Analysis & Scalability Limits
- **Trade-Offs:** Dense tick ladders trade ~240 KB RAM for $O(1)$ cache locality vs. $O(\log M)$ trees; asymmetric rounding (`floor` bid, `ceil` ask) trades calm fill share for spread safety.
- **10× Bottleneck:** At 500+ correlated instruments (>5M msgs/s), single-core CPU and cross-asset covariance bottleneck. **Remediation:** Shard instruments across core-pinned threads by issuer, reading a lock-free `VarHandle` factor snapshot.

### 8. AI Assistance Audit Log (Mandatory)
- **Tools:** Google Antigravity (Gemini / Claude) for co-design, UI, and test scaffolding.
- **Diagnosed Flaws & Fixes:**
  1. *Exposure Desync:* Adversary ledger decremented `workingSellLots` on resting fills without recording `onOrderAccepted` on spoof placement; `jqwik` shrinking caught `Negative workingSellLots: -2`, fixed via symmetric callbacks.
  2. *RNG & Shadow-Book Drift:* `AdversarialBots.reset()` omitted RNG re-seeding, and `WebSocketTournamentAdapter` omitted shadow-book lot reduction on `TRADE` frames; fixed via seed isolation and `reduceRestingOrderOnExternalFill`.
