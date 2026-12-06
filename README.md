# Yubi Engineering Challenge — Problem 3: Adversarial Market-Making Agent

A deterministic, allocation-free hot-path **Java 21** autonomous market-making engine engineered to capture bid-ask spreads while remaining resilient against **informed latency snipers**, **layered order-book spoofers**, and **inventory predators**. Includes a multi-seed held-out evaluation harness, a **JDK 21 WebSocket venue gateway**, and an embedded **React 18 + TypeScript Execution Desk** streamed over Server-Sent Events (SSE).

---

## One-Command Execution (Mandate #1 — Completes in < 15 Seconds)

### Option A: Local Maven + JDK 21+
```bash
make run
```
*(Compiles sources, runs all 12 JUnit 5 + `jqwik` invariant & `ThreadMXBean` zero-allocation tests, warms up HotSpot C2, executes the 4-regime attribution suite + 30-seed held-out robustness sweep [120 unseen market runs / 1.12M ticks], verifies `0` GC pauses, writes `target/benchmark_summary.json`, and exits `0`.)*

### Option B: Multi-Arch Reproducible Docker Container (`amd64` + `arm64`)
```bash
docker build -t yubi-mm-agent . && docker run --rm yubi-mm-agent
```

### Option C: Interactive Live React Execution Desk (For Live Technical Defense)
```bash
make ui
# Or via Docker:
docker run --rm -p 8080:8080 yubi-mm-agent --serve
```
Open `http://localhost:8080` to inspect the L2 Depth-of-Market ladder, 3-state Bayesian HMM regime posteriors, EXP3 bandit weights, and interactively inject **Sniper Sweeps**, **340-Lot Spoof Walls**, **Flash Crashes**, or adjust the **Max-Position Ceiling** live without restarting.

### Option D: External WebSocket Venue Gateway
```bash
java -Xms256m -Xmx256m -XX:+AlwaysPreTouch -XX:+UseG1GC -jar target/yubi-mm-agent.jar \
  --live-ws=wss://<venue-host>/ws --api-key=<token> --participant-id=1
```
*(Bridges JSON L3/trade venue feeds via `com.yubi.mm.gateway.WebSocketTournamentAdapter` with shadow-book fill synchronization and `CANCEL_ALL` shutdown safety; transport schema is modular in `JsonWireProtocol` to adapt to any venue spec.)*

---

## System Architecture & Execution Flow

```mermaid
flowchart LR
    RB["ZeroGcRingBuffer\n(Cache-Line Padded)"] --> LOB["O(1) Slab L3 Order Book\n(FIFO + STP + Age Tracking)"]
    LOB --> SENS["O(1) Microstructure Sensors\n(Age-Microprice, OFI, Hawkes, VPIN)"]
    SENS --> HMM["World Model: 3-State Bayesian HMM\nP(Benign), P(Toxic), P(Spoof)"]
    HMM --> SYS1["System 1 (<1 µs Reflex)\nAsymmetric GLFT + Cubic Skew"]
    HMM --> SYS2["System 2 (Online Meta-Learner)\nBelief-Gated Discounted EXP3 Bandit"]
    SYS2 --> SYS1
    SYS1 --> SHIELD["4-State Simplex Safety Shield\nNORMAL -> DEFENSIVE -> HALT -> PROBATION"]
    SHIELD --> EXEC["Anti-Flicker Quote Reconciler\n(Preserves FIFO Queue Priority)"]
    EXEC --> LOB
    LOB -. "25 Hz Conflated Snapshot" .-> UI["JDK HttpServer + SSE\nReact 18 Execution Desk"]
```

## Repository Structure

```text
yubi-challenge/
├── README.md          # Architectural execution flow and one-command runners
├── SUBMISSION.md      # Technical engineering write-up (<=800 words) & AI Audit Log
├── Dockerfile         # Pinned multi-arch (amd64/arm64) Node 20 + Temurin JDK 21 container
├── Makefile           # Single-command `make run`, `make ui`, `make sweep`, and `make test`
├── pom.xml            # Pinned Maven dependencies + Enforcer convergence
├── src/
│   ├── com/yubi/mm/   # Modular Java 21 engine (core, lob, signals, strategy, risk, sim, gateway, server)
│   └── ui/            # Pinned Vite + React 18 + TypeScript Execution Desk SPA
└── tests/
    └── com/yubi/mm/   # JUnit 5 edge-case, ThreadMXBean allocation, gateway, and jqwik invariant suites
```
