# Yubi Engineering Challenge — Problem 3: Adversarial Market-Making Agent

A zero-allocation, deterministic **Java 21** autonomous market-making engine engineered to harvest bid-ask spread while defending against **informed latency snipers**, **layered order-book spoofers**, and **inventory predators**. Includes an embedded **React 18 + TypeScript Live War-Room** streamed via lock-free Server-Sent Events (SSE).

---

## One-Command Execution (Mandate #1 — Runs in < 15 Seconds)

### Option A: Local Maven + JDK 21+
```bash
make run
```
*(Compiles UI & JVM sources, executes JUnit 5 + `jqwik` property-based fuzzing across 37,500+ adversarial ticks, warms up the HotSpot C2 JIT compiler, runs the 4-regime head-to-head tournament, writes `target/benchmark_summary.json`, and exits `0`.)*

### Option B: Reproducible Docker Container
```bash
docker build -t yubi-mm-agent . && docker run --rm yubi-mm-agent
```

### Option C: Interactive Live React War-Room (For Live Technical Defense)
```bash
make ui
# Or via Docker:
docker run --rm -p 8080:8080 yubi-mm-agent --serve
```
Open `http://localhost:8080` to inspect the live L2 order book, 3-state Bayesian HMM belief bars, EXP3 bandit weights, and interactively inject **Informed Sniper Sweeps**, **340-Lot Spoof Walls**, **Flash Crashes**, or dynamically slide the **Max-Position Risk Ceiling** without restarting.

---

## System Architecture & Execution Flow

```mermaid
flowchart LR
    LOB["O(1) Slab L3 Order Book\n(FIFO + STP + Age Tracking)"] --> SENS["Zero-GC Perception\n(Age-Microprice, OFI, Hawkes, VPIN)"]
    SENS --> HMM["World Model: 3-State Bayesian HMM\nP(Benign), P(Toxic), P(Spoof)"]
    HMM --> SYS1["System 1 (<1 µs Reflex)\nAsymmetric GLFT + Cubic Skew"]
    HMM --> SYS2["System 2 (Online Meta-Learner)\nDiscounted EXP3 Bandit on Markout"]
    SYS2 --> SYS1
    SYS1 --> SHIELD["4-State Simplex Safety Shield\nNORMAL -> DEFENSIVE -> HALT -> PROBATION"]
    SHIELD --> EXEC["Anti-Flicker Quote Reconciler\n(Preserves FIFO Queue Priority)"]
    EXEC --> LOB
    LOB -. "25 Hz Conflated Snapshot (0 Hot-Path GC)" .-> UI["JDK HttpServer + SSE\nReact 18 War-Room"]
```

## Repository Structure

```text
yubi-challenge/
├── README.md          # Architectural execution flow and one-command runners
├── SUBMISSION.md      # Concise <=800-word technical engineering write-up & AI Audit Log
├── Dockerfile         # Pinned multi-stage Node 22 + Temurin JDK 21 container build
├── Makefile           # Single-command `make run`, `make ui`, and `make test`
├── pom.xml            # Strictly pinned Maven dependencies + Enforcer convergence
├── src/
│   ├── com/yubi/mm/   # Modular zero-GC Java engine (core, lob, signals, strategy, risk, sim, server)
│   └── ui/            # Pinned Vite + React 18 + TypeScript Live War-Room SPA
└── tests/
    └── com/yubi/mm/   # JUnit 5 edge-case tests + jqwik property-based invariant fuzzing
```
