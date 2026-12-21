# Equities Algorithmic Execution & TCA Engine (Java 21 + Spring Boot 3)

A hybrid, event-driven equities algorithmic trading engine modeled after institutional front-office execution platforms for Asian markets (HKEX / SGX).

The system enforces a strict boundary between the **Cold Path (Spring Boot 3 Control Plane)** and the **Hot Path (Plain Java 21 Core Engine)** so REST APIs, configuration, and Prometheus observability never introduce reflection, dynamic proxies, or GC overhead into the execution loop.

![Architecture Diagram](docs/equities-algo-engine-architecture.png)

## Architecture Flow

```mermaid
flowchart TB
    subgraph COLD["Cold Path — Spring Boot 3 Control Plane"]
        API["REST API (/orders, /ticks, /risk/kill-switch, /tca, /metrics/latency)"]
        SVC["AlgoEngineService & EngineConfig"]
        ACT["Actuator & Micrometer (/actuator/prometheus)"]
        API --> SVC --> ACT
    end

    subgraph HOT["Hot Path — Plain Java 21 Core (Zero Spring Imports)"]
        LOOP["Single-Threaded Event Loop (LMAX Disruptor RingBuffer)"]
        STRAT["Execution Strategies (TWAP / VWAP / POV)\n+ AsianMarketRules (Board Lots & Dynamic Ticks)"]
        RISK["PreTradeRiskGate (Qty, Notional, 5% Collar, Kill Switch)"]
        FIX["OrderRouter & OrderReconciler (QuickFIX/J FIX 4.4)"]
        STATE["Order State & Disconnect Reconciliation (Idempotent)"]
        TCA["Post-Trade TCA Calculator (Arrival Slippage bps)"]

        LOOP --> STRAT --> RISK --> FIX
        STRAT --> STATE --> TCA
    end

    subgraph EXT["External / Simulator Layer"]
        MD["Market Data Replayer (0700.HK, D05.SI)"]
        EXCH["LocalExchangeSimulator (QuickFIX/J Acceptor)"]
    end

    SVC -- "ParentOrder" --> LOOP
    SVC -- "Kill Switch (volatile)" --> RISK
    MD -- "L1/L2 Ticks" --> LOOP
    FIX -- "FIX 35=D / 35=H" --> EXCH
    EXCH -- "FIX 35=8 (ExecReport)" --> LOOP
```

## Implemented Phases

| Phase | Scope | Key Engineering Concepts | Status |
| :--- | :--- | :--- | :--- |
| **Phase 1** | Hybrid Spring Boot Control Plane + Plain-Java Core (`TWAP`, `VWAP`, `AsianMarketRules`, `PreTradeRiskGate`, `TcaCalculator`) + Actuator/Prometheus | Fixed-point `long` pricing (`×10,000`), board-lot & tiered tick-size rules, pre-trade risk controls, Micrometer metrics | Implemented |
| **Phase 2** | **QuickFIX/J 3.0.2 (FIX 4.4)** `FixOrderRouter` & `LocalExchangeSimulator` | FIX session lifecycle (`35=A`, `35=0`), `NewOrderSingle (35=D)`, `ExecutionReport (35=8)` over loopback TCP | Implemented |
| **Phase 3** | **LMAX Disruptor 4.0.0** single-threaded event loop + **HdrHistogram** & **JMH 1.37** benchmarks | Lock-free RingBuffer (`ProducerType.MULTI`), single-writer state ownership, `p50 / p99 / p99.9` tail-latency telemetry | Implemented |
| **Phase 4** | **POV (Percentage of Volume)** strategy + FIX Disconnect/Reconnect Reconciliation | Live market-volume participation, `CONNECTED → DISCONNECTED → RECONCILING → CONNECTED` state machine, `OrderStatusRequest (35=H)`, idempotent fill guard | Implemented |

## Benchmarks

### Hot-Path Microbenchmark (JMH 1.37, Java 21)
Measures isolated `TwapStrategy.onMarketTick` + `AsianMarketRules` + `PreTradeRiskGate.validate` (`Mode.SampleTime`, 3 warmup / 5 measurement iterations, 1 fork, 155,061 samples):

| Metric | Latency |
| :--- | :--- |
| **Mean** | **46.88 ± 2.81 ns/op** |
| **p99** | **≤ 100 ns/op** *(bounded by 100 ns OS timer resolution)* |
| **p99.9** | **800 ns/op (0.8 µs)** |
| **p99.99** | **13.65 µs/op** |
| **Max** | **53.95 µs/op** |

> *Note: `p50` reports `≈ 0 ns/op` and `p90–p99` report `100 ns/op` due to ~100 ns `System.nanoTime()` clock granularity on Windows when individual operations complete in ~47 ns.*

### End-to-End Disruptor Replay (HdrHistogram)
Run `mvn test -Dtest=DisruptorLatencyTest` to capture paced tick-to-order latency (`p50 / p99 / p99.9` µs) on your machine after C2 JIT warmup.

## Quick Start

### 1. Run All Unit & Integration Tests
```bash
mvn test
```

### 2. Run JMH Hot-Path Microbenchmark
Use `exec:exec` (not `exec:java`) so the forked JMH JVM inherits the full test classpath:
```bash
mvn test-compile exec:exec -Dexec.classpathScope=test -Dexec.executable="java" -Dexec.args="-cp %classpath com.trading.algo.benchmark.AlgoHotPathBenchmark"
```

### 3. Start the Hybrid Spring Boot Application
```bash
mvn spring-boot:run
```
*(Set `algo.fix.enabled=true` in `application.properties` for live FIX 4.4 routing over `127.0.0.1:9876`, or `false` for async in-memory simulation.)*

### 4. Sample REST API Calls
```bash
# Submit a TWAP, VWAP, or POV Parent Order (0700.HK, board lot 100)
curl -X POST http://localhost:8080/api/v1/orders \
  -H "Content-Type: application/json" \
  -d '{
    "parentOrderId": 101,
    "symbol": "0700.HK",
    "side": "BUY",
    "totalQty": 1000,
    "limitPrice": 382.00,
    "startTimeMs": 1000,
    "endTimeMs": 5000,
    "boardLotSize": 100,
    "strategyType": "POV"
  }'

# Publish a Market Tick
curl -X POST http://localhost:8080/api/v1/ticks \
  -H "Content-Type: application/json" \
  -d '{
    "symbol": "0700.HK",
    "bidPrice": 379.80,
    "askPrice": 380.00,
    "lastPrice": 380.00,
    "lastQty": 2000,
    "timestampMs": 2000
  }'

# Query Post-Trade TCA Slippage (bps)
curl http://localhost:8080/api/v1/tca/101

# Query HdrHistogram Tick-to-Order Latency Percentiles
curl http://localhost:8080/api/v1/metrics/latency

# Trigger Emergency Global Kill Switch
curl -X POST "http://localhost:8080/api/v1/risk/kill-switch?active=true"

# Inspect Prometheus Metrics
curl http://localhost:8080/actuator/prometheus | grep algo_
```

## Documentation
* [Knowledge Transfer (KT) & Architecture Study Guide](docs/KT_DOCUMENT.md)