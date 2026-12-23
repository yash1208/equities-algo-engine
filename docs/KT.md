# Knowledge Transfer (KT) Document — Equities Algorithmic Execution & TCA Engine

## 1. System Purpose & Domain Context
Institutional clients (hedge funds, asset managers, pension funds) cannot send a 500,000-share equity order directly to an exchange without moving the market price against themselves. Instead, they submit a **Parent Order** to a broker's **Algorithmic Execution Engine**, which breaks it into smaller **Child Orders** over time or volume, routes them to exchanges via **FIX 4.4**, enforces regulatory **Pre-Trade Risk Controls**, and measures execution quality via **Post-Trade Transaction Cost Analysis (TCA)**.

---

## 2. Hybrid Architecture: Hot Path vs. Cold Path
A core design rule of this project is strict separation of concerns:

| Layer | Package | Tech Stack | Responsibility |
| :--- | :--- | :--- | :--- |
| **Cold Path (Control Plane)** | `com.trading.algo.control.*` | Spring Boot 3, Web, Actuator, Micrometer | REST API intake, `application.properties` config, Spring `@Bean` wiring, Prometheus metrics |
| **Hot Path (Execution Core)** | `com.trading.algo.core.*` | Plain Java 21, LMAX Disruptor, QuickFIX/J, HdrHistogram | **Zero Spring imports.** Deterministic tick processing, algo slicing, pre-trade risk, FIX routing, reconciliation, TCA |

**Why this matters:** Spring's reflection, AOP proxies, and Jackson JSON deserialization allocate short-lived heap objects that cause Garbage Collection (GC) pauses. Keeping `com.trading.algo.core.*` in plain Java keeps the execution path fast, deterministic, and easy to microbenchmark with JMH.

---

## 3. Phase 1: Core Engine, Asian Microstructure, Risk & TCA

### Fixed-Point `long` Pricing (`PRICE_SCALE = 10_000L`)
* `double` introduces binary floating-point drift (e.g., `0.1 + 0.2 != 0.3`).
* `BigDecimal` allocates immutable objects on every arithmetic operation, causing GC pressure at high tick rates.
* Fixed-point `long` scaling (`380.20` → `3_802_000L`) provides exact decimal math in CPU registers with zero heap allocation. Conversion from `double` happens only at the Cold Path boundary (`AlgoEngineService`) and FIX boundary (`FixOrderRouter`).

### Asian Equities Microstructure (`AsianMarketRules`)
* **Board-Lot Sizing:** Exchanges like HKEX and SGX trade in fixed board lots (commonly 100 shares). `roundDownToBoardLot` floors child slices to board-lot multiples to avoid odd-lot rejects or penalties.
* **Dynamic Tiered Tick Tables:** Minimum price increments change by price band (e.g., `0.01` below `$10`, `0.05` below `$100`, `0.20` between `$200–$500`).
  * `BUY` orders round **down** (never pay above limit).
  * `SELL` orders round **up** (never sell below limit).

### Execution Strategies (Phase 1)
* **TWAP (`TwapStrategy`):** Slices evenly across `[startTimeMs, endTimeMs]`. Computes `targetCumQty = (totalQty * elapsed) / duration`, subtracts `sentQty`, and floors the deficit to a board lot.
* **VWAP (`VwapStrategy`):** Allocates slices according to a normalized intraday volume curve (e.g., `{0.30, 0.15, 0.15, 0.40}` modeling the U-shaped Asian market volume profile at open/close).

### Pre-Trade Risk Gate (`PreTradeRiskGate`)
Every child order passes four in-memory checks before hitting `OrderRouter`:
1. **Global Kill Switch:** `volatile boolean killSwitchActive` halts all outbound routing immediately across threads.
2. **Quantity Limit:** Rejects `qty <= 0` or `qty > maxChildQty`.
3. **Notional Limit:** Uses `Math.multiplyExact(limitPrice, qty)` to guard against `long` overflow and enforces `maxChildNotionalScaled`.
4. **Fat-Finger Price Collar:** Rejects orders deviating more than `maxCollarBps` (e.g., 500 bps = 5%) from `tick.midPrice()`.

### Post-Trade TCA (`TcaCalculator`)
Computes execution slippage in **basis points (1 bps = 0.01%)** against the arrival mid-price:
* For **BUY**: `(avgFillPrice - benchmark) / benchmark × 10,000`
* For **SELL**: `(benchmark - avgFillPrice) / benchmark × 10,000`
* Positive bps = unfavorable slippage; negative bps = price improvement.

---

## 4. Phase 2: QuickFIX/J (FIX 4.4) Order Routing
`FixOrderRouter` implements `OrderRouter`, `OrderReconciler`, and QuickFIX/J's `Application`, connecting to `LocalExchangeSimulator` over loopback TCP (`127.0.0.1:9876`).

### Key FIX 4.4 Message Types & Tags
| Message | Tag `35` | Direction | Key Tags |
| :--- | :--- | :--- | :--- |
| **Logon / Heartbeat** | `A` / `0` | Bidirectional | `34` (`MsgSeqNum`), `49` (`SenderCompID`), `56` (`TargetCompID`) |
| **NewOrderSingle** | `D` | Engine → Exchange | `11` (`ClOrdID`), `55` (`Symbol`), `54` (`Side`: 1=Buy, 2=Sell), `38` (`OrderQty`), `40` (`OrdType`: 2=Limit), `44` (`Price`) |
| **ExecutionReport** | `8` | Exchange → Engine | `150` (`ExecType`: 0=New, F=Trade, 4=Canceled, 8=Rejected, I=OrderStatus), `39` (`OrdStatus`), `32` (`LastQty`), `31` (`LastPx`) |
| **OrderStatusRequest** | `H` | Engine → Exchange | `11` (`ClOrdID`), `55` (`Symbol`), `54` (`Side`) — used during Phase 4 reconciliation |

**Implementation detail:** `FixOrderRouter.fromApp` uses direct `instanceof` dispatch rather than reflection-based `MessageCracker` to keep message handling lightweight.

---

## 5. Phase 3: LMAX Disruptor, HdrHistogram & JMH Benchmarks

### Single-Threaded Event Loop (`AlgoDisruptorEngine`)
* **Problem solved:** HTTP requests (parent orders/ticks) and QuickFIX/J callbacks (execution reports) arrive on different threads. Locking strategies with `synchronized` introduces contention and unpredictable latency.
* **Solution:** All producers publish into a pre-allocated 16,384-slot **LMAX Disruptor RingBuffer** (`ProducerType.MULTI`, `YieldingWaitStrategy`). A single consumer thread (`algo-core-event-loop`) owns all mutable `HashMap`/`ArrayList` state with zero locks.
* **Cold-path reads:** `tcaSnapshots` is updated as an immutable record in a `ConcurrentHashMap`, allowing REST `/tca` calls to read without blocking the hot path.

### Engineering Lesson 1: Avoiding RingBuffer Self-Deadlock
Never publish back into a RingBuffer synchronously from inside its own consumer thread. If producers saturate the RingBuffer, the consumer thread blocks waiting for *itself* to free a slot.
* **Fix applied:** Both `DisruptorLatencyTest` (dedicated `ExecutorService`) and `EngineConfig`'s in-memory fallback (`CompletableFuture.runAsync`) dispatch simulated fills asynchronously off the consumer thread—matching how QuickFIX/J's separate I/O thread operates in production.

### Engineering Lesson 2: Queue Saturation vs. True Latency (HdrHistogram)
* **Unthrottled burst test** (100,000 ticks blasted in a tight loop into a 16,384-slot buffer) produced `p50 ≈ 5.58 ms` and `max ≈ 11.00 ms`. Because `p50 ≈ 0.5 × max`, that measured **RingBuffer queue wait time + cold JVM warmup**, not strategy latency.
* **Proper measurement:** Run a warmup pass so C2 JIT compiles the hot path, call `engine.resetLatencyStats()`, and pace ticks at a realistic feed rate (e.g., 50,000 ticks/sec using `Thread.onSpinWait()`).

### Engineering Lesson 3: JMH Microbenchmarking & Clock Quantization
* **Measured JMH result:** **46.88 ± 2.81 ns/op mean**, **800 ns p99.9**, **13.65 µs p99.99** across 155,061 samples.
* **Windows `System.nanoTime()` granularity (~100 ns):** Because a ~47 ns operation finishes faster than one 100 ns clock tick, `p50` rounds to `0 ns` and `p90–p99` quantize to `100 ns`. Always cite the mean and `p99.9` rather than claiming "0 ns p50".
* **Maven classpath gotcha:** Run JMH via `mvn test-compile exec:exec` (passing `-cp %classpath`) rather than `mvn exec:java`, otherwise JMH's forked JVM throws `ClassNotFoundException: org.openjdk.jmh.runner.ForkedMain`.

---

## 6. Phase 4: POV Strategy & Disconnect Reconciliation

### Percentage of Volume (`PovStrategy`)
Tracks live traded market volume (`observedMarketVolume += tick.lastQty()`). Targets `Math.min(parentOrder.totalQty(), Math.round(observedMarketVolume * participationRate))`, naturally speeding up in liquid periods and slowing down during midday lulls. Tracks `openChildQty` so rejected/canceled slices are safely released back to the schedule.

### Disconnect / Reconnect State Machine (Zero Over-Fill Guarantee)
The highest-risk failure mode in algorithmic trading is **over-filling** after a network drop (re-sending a slice because an in-flight fill report was lost).

```text
CONNECTED ──(FIX onLogout)──▶ DISCONNECTED ──(FIX onLogon + open orders)──▶ RECONCILING ──(all open orders terminal)──▶ CONNECTED
```

1. **On Disconnect (`SESSION_DISCONNECTED`):** `handleMarketTick` immediately returns early—no new child orders are sliced while blind.
2. **On Reconnect (`SESSION_RECONNECTED`):** If `openChildOrders` is non-empty, state transitions to `RECONCILING` and the engine sends `FIX 35=H (OrderStatusRequest)` for every in-flight `ClOrdID`.
3. **Idempotent Fill Guard (`terminalChildIds`):** Once a `childOrderId` reaches a terminal status (`FILLED`, `CANCELED`, `REJECTED`), it is recorded in `terminalChildIds`. Duplicate or replayed execution reports are ignored so `filledQty` is never double-counted.
4. **Safe Resume:** Once `openChildOrders` drains to empty, state returns to `CONNECTED` and the algo slices only the true remaining quantity.

---

## 7. Quick Interview Q&A Reference
* **Q: Why not use Spring `@Service` or JPA inside the strategy engine?**
  * *A:* Reflection, proxies, and database I/O introduce millisecond-scale jitter and GC pauses. Keeping the core in plain Java on a single Disruptor thread keeps hot-path execution deterministic (~47 ns/op in JMH) while Spring Boot still handles REST APIs, configuration, and Prometheus observability on the cold path.
* **Q: How do you prevent over-filling when the exchange link drops mid-order?**
  * *A:* Session disconnect/reconnect events flow through the same single-threaded Disruptor loop as ticks and fills. On `onLogout`, slicing pauses (`DISCONNECTED`). On `onLogon`, any in-flight `ClOrdID`s are reconciled via `FIX 35=H` in `RECONCILING` state with a `terminalChildIds` idempotency set before resuming.
* **Q: Why use `HdrHistogram` instead of average latency?**
  * *A:* Averages hide tail spikes from GC or OS scheduling. Trading desks optimize `p99` and `p99.9` tail latency because a single slow order during a volatile market open can cause significant slippage.