package com.trading.algo.disruptor;

import com.trading.algo.core.engine.AlgoDisruptorEngine;
import com.trading.algo.core.engine.LatencyRecorder;
import com.trading.algo.core.model.*;
import com.trading.algo.core.risk.PreTradeRiskGate;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class DisruptorLatencyTest {

    private static final long SCALE = MarketTick.PRICE_SCALE;

    @Test
    void replaysPacedTicksAfterWarmupAndRecordsTrueLatency() throws Exception {
        PreTradeRiskGate riskGate = new PreTradeRiskGate(10_000, 10_000L * 500 * SCALE, 500);
        AtomicReference<AlgoDisruptorEngine> engineRef = new AtomicReference<>();
        ExecutorService exchangeIoThread = Executors.newSingleThreadExecutor();

        int warmupSlices = 500;
        int measuredSlices = 1_000;
        CountDownLatch warmupDone = new CountDownLatch(warmupSlices);
        CountDownLatch measuredDone = new CountDownLatch(measuredSlices);

        AlgoDisruptorEngine engine = new AlgoDisruptorEngine(riskGate, child -> {
            if (child.parentOrderId() == 100L) {
                warmupDone.countDown();
            } else {
                measuredDone.countDown();
            }
            exchangeIoThread.execute(() -> engineRef.get().publishExecutionReport(new ExecutionReport(
                    child.childOrderId(), child.parentOrderId(),
                    child.qty(), child.limitPrice(),
                    ExecutionReport.Status.FILLED, System.currentTimeMillis()
            )));
        });
        engineRef.set(engine);
        engine.start();

        try {
            // 1. Warmup phase (lets C2 JIT compile the hot path)
            ParentOrder warmupOrder = new ParentOrder(100L, "0700.HK", Side.BUY, 50_000, 385 * SCALE, 0L, 50_000L, 100);
            engine.publishParentOrder(warmupOrder, "TWAP");
            for (long t = 1; t <= 50_000L; t++) {
                long ask = 380 * SCALE + (t % 5) * 2_000L;
                engine.publishMarketTick(new MarketTick("0700.HK", ask - 2_000L, ask, ask, 500, t));
            }
            assertTrue(warmupDone.await(5, TimeUnit.SECONDS), "Warmup timed out");

            // Clear warmup latency samples
            engine.resetLatencyStats();

            // 2. Measured phase: paced at 50,000 ticks/sec (1 tick every 20 µs)
            ParentOrder measuredOrder = new ParentOrder(201L, "0700.HK", Side.BUY, 100_000, 385 * SCALE, 0L, 10_000L, 100);
            engine.publishParentOrder(measuredOrder, "TWAP");

            long intervalNs = 20_000L; // 20 µs pacing
            long nextSendNs = System.nanoTime();
            for (long t = 1; t <= 10_000L; t++) {
                while (System.nanoTime() < nextSendNs) {
                    Thread.onSpinWait();
                }
                nextSendNs += intervalNs;

                long ask = 380 * SCALE + (t % 5) * 2_000L;
                engine.publishMarketTick(new MarketTick("0700.HK", ask - 2_000L, ask, ask, 500, t));
            }

            assertTrue(measuredDone.await(5, TimeUnit.SECONDS), "Measured run timed out");

            LatencyRecorder.Snapshot stats = engine.getLatencySnapshot();
            System.out.printf(
                    "Paced Disruptor Tick-to-Order Latency (n=%d): p50=%.2f µs | p99=%.2f µs | p99.9=%.2f µs | max=%.2f µs%n",
                    stats.sampleCount(), stats.p50Us(), stats.p99Us(), stats.p999Us(), stats.maxUs()
            );

            assertEquals(measuredSlices, stats.sampleCount());
        } finally {
            engine.shutdown();
            exchangeIoThread.shutdownNow();
        }
    }
}