**Submission Header:** Problem 3 – Adversarial Market-Making Agent
**Candidate Name:** VIGNESH G A
**Institution & Roll Identifier:** VIT | 23BCE7930
**GitHub Repository Link:** https://github.com/Vicky-cmd-run/yubi-challenge-23BCE7930
**Target Commit Hash:** See frozen HEAD commit SHA (submitted to coordinator)

### 1. Problem Definition
Market makers quote continuous two-sided liquidity to earn bid-ask spreads while facing **inventory drift** and **adverse selection** (informed snipers sweeping stale quotes ahead of fundamental jumps, plus spoofers distorting book depth). We engineer a deterministic, sub-microsecond Java 21 agent that harvests spread profitably while enforcing strict exposure and capital invariants under toxic order flow.

### 2. Solution Approach with Use Case
1. **L3 Matching (`O(1)`):** Events update a zero-allocation FIFO `LimitOrderBook` tracking resting order age.
2. **Perception & Belief:** Incremental sensors compute VPIN, OFI, Hawkes intensity, and age-discounted microprice, driving an online **3-State Bayesian HMM** over $[P(\text{Benign}), P(\text{Toxic}), P(\text{Spoof})]$.
3. **Dual-Process Policy:** **System 1** computes inventory-skewed GLFT quotes in `<1 µs`; **System 2** runs a **Discounted EXP3 Bandit** tuning risk/toxicity arms online from 15ms post-fill markouts.
4. **Safety Shield:** Projects quotes onto hard spread, position, and circuit-breaker invariants.
- **Trade-Off:** Ceding ~40% calm-regime volume via toxicity shields to prevent `-400+ USD` sniper wipeouts during jump shocks.

### 3. User Interface Design
An embedded JDK `HttpServer` streams conflated 25 Hz snapshots via Server-Sent Events (SSE) to a **React 18 + TypeScript War-Room** (`--serve`). Reviewers inspect live PnL attribution, L2 depth, HMM beliefs, and EXP3 weights while injecting Sniper sweeps, 340-lot Spoof walls, Flash Crashes, or sliding `maxPosition` live with zero hot-path GC impact.

### 4. System Architecture & Technical Approach
- **Domain Formulation:**
  - *Anti-Spoof Fair Value:* $\hat{s}_t = (1 - p_{\text{spoof}})s^{\text{age}}_t + p_{\text{spoof}} s^{\text{mid}}_t$, weighting top-book depth by $1 - e^{-\Delta t / 25\text{ms}}$ to neutralize ephemeral spoof walls.
  - *Skew & Asymmetric Spread:* $r_t = \hat{s}_t - q\gamma\sigma_t^2 - c(q/Q_{\max})^3\sigma_t + \text{drift}_{\text{informed}}$. Signed Hawkes pressure $(\lambda^+ - \lambda^-)$ widens the attacked side asymmetrically.
- **Data Structures & Runtime:** Structure-of-Arrays `OrderSlotPool` slab + dense tick ladder + Fibonacci-hashed `Long2IntOpenHashMap` with **Knuth Algorithm R backward-shift deletion** (zero tombstones across millions of cancels). Cash and fees use exact `long` sub-ticks (`10,000 sub-ticks = $0.01`), avoiding `BigDecimal` GC pauses and IEEE-754 float drift.

### 5. Invariants, Concurrency & Edge Conditions
- **Single-Writer Determinism:** Sequential event-loop execution eliminates lock contention and guarantees bit-for-bit replay parity.
- **Invariants (`tests/`):** (1) *Positive Spread & Post-Only Collar:* $P_{\text{bid}} < P_{\text{ask}}$, zero BBO crosses or wash-trades (`STP_CANCEL_RESTING`); (2) *Worst-Case Ceiling:* $|q_t + q^{\text{working}}_t + q^{\text{new}}_t| \le Q_{\max}$; (3) *Conservation:* $\text{Cash} + q_t S_t \equiv \text{Equity}_t$ via `Math.addExact`; (4) *4-State Simplex Breaker:* `NORMAL -> DEFENSIVE -> HALT -> PROBATION_REENTRY` cancels all quotes within 1 tick on drawdown or toxic bleed.
- **Edge Cases:** `jqwik` fuzzes 37,500+ randomized ticks across flash crashes, 2ms spoof traps, partial fills, and dynamic limit changes.

### 6. Empirical Benchmarks & Performance Metrics
*Setup: Temurin Java 21 on ARM64, ZGC, 12k-tick C2 warmup, Merton Jump-Diffusion + Markov volatility, $S_0=\$100$, $Q_{\max}=80$, `-1 bps` maker rebate:*

| Scenario | Our PnL | Pure-AS | Naive MM | Max DD | Sharpe | p50 / p99 | Invar |
| :--- | ---: | ---: | ---: | ---: | ---: | ---: | :---: |
| Calm (8k) | +\$22.14 | +\$91.11 | +\$29.28 | \$65.69 | 1.31 | 125ns / 1.00µs | PASS |
| Sniper Shocks (8k) | **+\$1,323.64** | -\$2,460.37 | -\$2,603.35 | \$181.44 | **2.05** | 459ns / 15.7µs | PASS |
| Spoof Attack (8k) | **+\$213.17** | -\$322.90 | -\$353.97 | \$37.63 | **7.11** | 250ns / 2.92µs | PASS |
| **Tournament (12k)** | **+\$9.44** | +\$23.58 | +\$5.33 | **\$14.82** | 0.27 | **125ns / 0.54µs** | **PASS** |

*(Total across all 4 regimes: **+\$1,568.39** vs Pure-AS -\$2,668.58 and Naive -\$2,922.71; 48k ticks execute in ~95 ms.)*

### 7. Trade-Off Analysis & Scalability Limits
- **Trade-Offs:** Dense tick arrays trade ~240 KB RAM for $O(1)$ cache locality vs. $O(\log M)$ trees; asymmetric quantization (`floor` bid, `ceil` ask) trades marginal fills for guaranteed spread protection.
- **10× Scale Bottleneck:** At 500+ correlated instruments (>5M msgs/s), single-core throughput and cross-asset covariance bottleneck. **Remediation:** Shard instruments across core-pinned Disruptor threads by issuer, reading a lock-free `VarHandle` factor snapshot.

### 8. AI Assistance Audit Log (Mandatory)
- **Tools:** Google Antigravity (Gemini) for architecture co-design and scaffolding.
- **Diagnosed Flaws & Fixes:**
  1. *Working-Exposure Desync:* Initial adversary ledger decremented `workingSellLots` on resting fills without recording `onOrderAccepted` on spoof placement. `jqwik` shrinking (`seed=170 -> seed=1`) caught `Negative workingSellLots: -2` when a 2ms spoof wall was swept mid-flight; fixed via symmetric lifecycle routing.
  2. *Probation Queue Trap:* Requiring positive-markout fills to exit wide `PROBATION_REENTRY` spreads caused livelock since only large toxic sweeps reached wide quotes; fixed via a calm-belief recovery timer ($P(\text{Benign}) \ge 0.60$ for 50 ticks).
