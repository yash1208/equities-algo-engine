package com.trading.algo.strategy;

import com.trading.algo.core.engine.AlgoDisruptorEngine;
import com.trading.algo.core.model.*;
import com.trading.algo.core.risk.PreTradeRiskGate;
import com.trading.algo.core.strategy.PovStrategy;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class Phase4PovAndReconciliationTest {

    private static final long SCALE = MarketTick.PRICE_SCALE;

    @Test
    void povTracksLiveMarketVolumeAndRespectsBoardLots() {
        PreTradeRiskGate riskGate = new PreTradeRiskGate(5_000, 5_000L * 500 * SCALE, 500);
        PovStrategy pov = new PovStrategy(riskGate, 0.10); // 10% participation

        ParentOrder parent = new ParentOrder(301L, "0700.HK", Side.BUY, 500, 385 * SCALE, 0L, 10_000L, 100);
        pov.onParentOrder(parent);

        List<Long> sliceQtys = new ArrayList<>();
        // Market trades: 1,500 -> target 150 -> board lot 100
        //                1,500 (cum 3,000) -> target 300 -> slice 200
        //                2,000 (cum 5,000) -> target 500 -> slice 200
        long[] marketVolumes = {1_500L, 1_500L, 2_000L};

        for (int i = 0; i < marketVolumes.length; i++) {
            long ts = (i + 1) * 1_000L;
            MarketTick tick = new MarketTick("0700.HK", 379_8000L, 380_0000L, 380_0000L, marketVolumes[i], ts);
            pov.onMarketTick(tick, child -> {
                sliceQtys.add(child.qty());
                pov.onExecutionReport(new ExecutionReport(
                        child.childOrderId(), child.parentOrderId(),
                        child.qty(), child.limitPrice(), ExecutionReport.Status.FILLED, ts
                ));
            });
        }

        assertEquals(List.of(100L, 200L, 200L), sliceQtys);
        assertEquals(500L, pov.getFilledQty());
        assertTrue(pov.isComplete());
    }

    @Test
    void disconnectPausesAlgoAndReconcilesInFlightOrderWithoutOverfilling() throws Exception {
        PreTradeRiskGate riskGate = new PreTradeRiskGate(5_000, 5_000L * 500 * SCALE, 500);
        AtomicReference<AlgoDisruptorEngine> engineRef = new AtomicReference<>();

        // Simulated exchange state: stores every order received
        Map<Long, ChildOrderRequest> exchangeOrders = new ConcurrentHashMap<>();
        AtomicBoolean dropInboundFills = new AtomicBoolean(false);
        CountDownLatch firstFillLatch = new CountDownLatch(1);
        CountDownLatch inFlightSentLatch = new CountDownLatch(1);
        CountDownLatch allCompleteLatch = new CountDownLatch(1);

        AlgoDisruptorEngine engine = new AlgoDisruptorEngine(
                riskGate,
                // OrderRouter: exchange fills immediately, but drops report if network is down
                child -> {
                    exchangeOrders.put(child.childOrderId(), child);
                    if (!dropInboundFills.get()) {
                        engineRef.get().publishExecutionReport(new ExecutionReport(
                                child.childOrderId(), child.parentOrderId(),
                                child.qty(), child.limitPrice(),
                                ExecutionReport.Status.FILLED, System.currentTimeMillis()
                        ));
                        firstFillLatch.countDown();
                    } else {
                        // Simulates child #2 filled at exchange, but fill dropped on disconnect
                        inFlightSentLatch.countDown();
                    }
                },
                // OrderReconciler (FIX 35=H): exchange answers with the missed FILLED report
                openChild -> {
                    ChildOrderRequest stored = exchangeOrders.get(openChild.childOrderId());
                    if (stored != null) {
                        engineRef.get().publishExecutionReport(new ExecutionReport(
                                stored.childOrderId(), stored.parentOrderId(),
                                stored.qty(), stored.limitPrice(),
                                ExecutionReport.Status.FILLED, System.currentTimeMillis()
                        ));
                    }
                }
        );
        engineRef.set(engine);
        engine.start();

        try {
            // Buy 1,000 shares via POV (10% participation)
            ParentOrder parent = new ParentOrder(401L, "D05.SI", Side.BUY, 1_000, 45 * SCALE, 0L, 10_000L, 100);
            engine.publishParentOrder(parent, "POV");

            // 1. Normal tick: 2,000 vol -> routes Child #1 (200 shares) and fills
            engine.publishMarketTick(new MarketTick("D05.SI", 42_0000L, 42_0500L, 42_0500L, 2_000L, 1_000L));
            assertTrue(firstFillLatch.await(2, TimeUnit.SECONDS));

            // 2. Network drops right as Child #2 (200 shares) is sent
            dropInboundFills.set(true);
            engine.publishMarketTick(new MarketTick("D05.SI", 42_0000L, 42_0500L, 42_0500L, 2_000L, 2_000L));
            assertTrue(inFlightSentLatch.await(2, TimeUnit.SECONDS));
            engine.publishSessionDisconnected();

            // 3. Ticks arrive while disconnected -> engine must stay paused (no new orders)
            engine.publishMarketTick(new MarketTick("D05.SI", 42_0000L, 42_0500L, 42_0500L, 5_000L, 3_000L));
            engine.publishMarketTick(new MarketTick("D05.SI", 42_0000L, 42_0500L, 42_0500L, 5_000L, 4_000L));
            Thread.sleep(100);
            assertEquals(AlgoDisruptorEngine.SessionState.DISCONNECTED, engine.getSessionState());
            assertEquals(2L, engine.getChildOrdersRouted(), "Must not route orders while disconnected");

            // 4. Reconnect -> engine reconciles Child #2 (via 35=H), restores CONNECTED state
            dropInboundFills.set(false);
            engine.publishSessionReconnected();
            Thread.sleep(100);
            assertEquals(AlgoDisruptorEngine.SessionState.CONNECTED, engine.getSessionState());
            assertEquals(400L, engine.getTcaSnapshot(401L).filledQty());

            // 5. Remaining volume arrives -> slices only the remaining 600 shares (zero over-fill)
            engine.publishMarketTick(new MarketTick("D05.SI", 42_0000L, 42_0500L, 42_0500L, 6_000L, 5_000L));
            long deadline = System.currentTimeMillis() + 2_000;
            while (System.currentTimeMillis() < deadline && !engine.getTcaSnapshot(401L).complete()) {
                Thread.sleep(20);
            }

            AlgoDisruptorEngine.TcaSnapshot tca = engine.getTcaSnapshot(401L);
            assertTrue(tca.complete());
            assertEquals(1_000L, tca.filledQty(), "Exact fill quantity with zero over-fill");
            assertEquals(3L, engine.getChildOrdersRouted());
        } finally {
            engine.shutdown();
        }
    }
}
