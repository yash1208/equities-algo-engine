package com.trading.algo.core;

import com.trading.algo.core.model.*;
import com.trading.algo.core.risk.PreTradeRiskGate;
import com.trading.algo.core.risk.RiskDecision;
import com.trading.algo.core.strategy.TwapStrategy;
import com.trading.algo.core.strategy.VwapStrategy;
import com.trading.algo.core.tca.TcaCalculator;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AlgoEngineTest {

    private static final long SCALE = MarketTick.PRICE_SCALE;

    @Test
    void twapSlicesOrderAndComputesTcaSlippage() {
        PreTradeRiskGate riskGate = new PreTradeRiskGate(5_000, 5_000L * 500 * SCALE, 500);
        TwapStrategy twap = new TwapStrategy(riskGate);

        // Buy 1,000 shares of 0700.HK (board lot 100) over 4 seconds
        ParentOrder parent = new ParentOrder(1L, "0700.HK", Side.BUY, 1_000, 382 * SCALE, 1_000L, 5_000L, 100);
        twap.onParentOrder(parent);

        List<ChildOrderRequest> sentOrders = new ArrayList<>();
        List<ExecutionReport> fills = new ArrayList<>();

        long arrivalMid = 380 * SCALE;
        long[] timestamps = {2_000L, 3_000L, 4_000L, 5_000L};
        long[] askPrices  = {380 * SCALE, 380 * SCALE + 2_000L, 380 * SCALE + 4_000L, 380 * SCALE + 6_000L};

        for (int i = 0; i < timestamps.length; i++) {
            MarketTick tick = new MarketTick("0700.HK", askPrices[i] - 2_000L, askPrices[i], askPrices[i], 500, timestamps[i]);
            twap.onMarketTick(tick, child -> {
                sentOrders.add(child);
                ExecutionReport fill = new ExecutionReport(
                        child.childOrderId(), child.parentOrderId(),
                        child.qty(), child.limitPrice(),
                        ExecutionReport.Status.FILLED, tick.timestampMs()
                );
                fills.add(fill);
                twap.onExecutionReport(fill);
            });
        }

        assertTrue(twap.isComplete());
        assertEquals(1_000, twap.getFilledQty());
        assertEquals(4, sentOrders.size());
        // Every child order respects the 100-share board lot
        assertTrue(sentOrders.stream().allMatch(o -> o.qty() % 100 == 0));

        double slippage = TcaCalculator.slippageBps(Side.BUY, arrivalMid, fills);
        assertTrue(slippage > 0.0 && slippage < 20.0);
    }

    @Test
    void riskGateBlocksFatFingerAndKillSwitch() {
        PreTradeRiskGate riskGate = new PreTradeRiskGate(5_000, 5_000L * 500 * SCALE, 500);
        ChildOrderRequest fatFinger = new ChildOrderRequest(1L, 1L, "0700.HK", Side.BUY, 420 * SCALE, 100, 1_000L);

        assertEquals(RiskDecision.REJECT_PRICE_COLLAR, riskGate.validate(fatFinger, 380 * SCALE));

        riskGate.activateKillSwitch();
        ChildOrderRequest normal = new ChildOrderRequest(2L, 1L, "0700.HK", Side.BUY, 380 * SCALE, 100, 1_000L);
        assertEquals(RiskDecision.REJECT_KILL_SWITCH, riskGate.validate(normal, 380 * SCALE));
    }

    @Test
    void vwapFollowsUShapedVolumeCurve() {
        PreTradeRiskGate riskGate = new PreTradeRiskGate(5_000, 5_000L * 500 * SCALE, 500);
        double[] uShapedCurve = {0.30, 0.10, 0.10, 0.50};
        VwapStrategy vwap = new VwapStrategy(riskGate, uShapedCurve);

        ParentOrder parent = new ParentOrder(2L, "D05.SI", Side.SELL, 1_000, 40 * SCALE, 0L, 4_000L, 100);
        vwap.onParentOrder(parent);

        List<Long> sliceQtys = new ArrayList<>();
        for (long t : new long[]{500L, 1_500L, 2_500L, 3_500L}) {
            MarketTick tick = new MarketTick("D05.SI", 42 * SCALE, 42 * SCALE + 500L, 42 * SCALE, 1_000, t);
            vwap.onMarketTick(tick, child -> {
                sliceQtys.add(child.qty());
                vwap.onExecutionReport(new ExecutionReport(
                        child.childOrderId(), child.parentOrderId(),
                        child.qty(), child.limitPrice(), ExecutionReport.Status.FILLED, t
                ));
            });
        }

        assertEquals(List.of(300L, 100L, 100L, 500L), sliceQtys);
        assertTrue(vwap.isComplete());
    }
}