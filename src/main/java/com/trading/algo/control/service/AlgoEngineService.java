/*package com.trading.algo.control.service;

import com.trading.algo.control.dto.MarketTickDto;
import com.trading.algo.control.dto.ParentOrderDto;
import com.trading.algo.control.dto.TcaResponseDto;
import com.trading.algo.core.model.*;
import com.trading.algo.core.risk.PreTradeRiskGate;
import com.trading.algo.core.router.FixOrderRouter;
import com.trading.algo.core.router.OrderRouter;
import com.trading.algo.core.strategy.ExecutionStrategy;
import com.trading.algo.core.strategy.TwapStrategy;
import com.trading.algo.core.strategy.VwapStrategy;
import com.trading.algo.core.tca.TcaCalculator;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Service
public class AlgoEngineService {

	private static final double[] DEFAULT_ASIAN_VWAP_CURVE = { 0.30, 0.15, 0.15, 0.40 };

	private final PreTradeRiskGate riskGate;
	private final Counter childOrdersSentCounter;
	private final Counter killSwitchTriggerCounter;
	private final Timer tickToOrderTimer;

	private final Map<Long, ParentOrder> parentOrders = new ConcurrentHashMap<>();
	private final Map<Long, ExecutionStrategy> activeStrategies = new ConcurrentHashMap<>();
	private final Map<Long, Long> arrivalMidPrices = new ConcurrentHashMap<>();
	private final Map<Long, List<ExecutionReport>> fillHistory = new ConcurrentHashMap<>();

	// Inside AlgoEngineService.java — replace the constructor & onMarketTick routing block:
	private final OrderRouter orderRouter;

	public AlgoEngineService(PreTradeRiskGate riskGate,
	                         MeterRegistry meterRegistry,
	                         Optional<FixOrderRouter> fixOrderRouter) {
	    this.riskGate = riskGate;
	    this.childOrdersSentCounter = Counter.builder("algo.child.orders.sent")
	            .description("Total child orders routed to exchange")
	            .register(meterRegistry);
	    this.killSwitchTriggerCounter = Counter.builder("algo.risk.killswitch.triggers")
	            .description("Number of times global kill switch was activated")
	            .register(meterRegistry);
	    this.tickToOrderTimer = Timer.builder("algo.tick.to.order.latency")
	            .description("Tick processing to child order routing latency")
	            .publishPercentiles(0.5, 0.99, 0.999)
	            .register(meterRegistry);

	    if (fixOrderRouter.isPresent()) {
	        FixOrderRouter router = fixOrderRouter.get();
	        router.setReportListener(this::handleExecutionReport);
	        this.orderRouter = router;
	    } else {
	        // Phase 1 in-memory fallback
	        this.orderRouter = child -> handleExecutionReport(new ExecutionReport(
	                child.childOrderId(), child.parentOrderId(),
	                child.qty(), child.limitPrice(),
	                ExecutionReport.Status.FILLED, System.currentTimeMillis()
	        ));
	    }
	}

	public void handleExecutionReport(ExecutionReport report) {
	    ExecutionStrategy strategy = activeStrategies.get(report.parentOrderId());
	    if (strategy != null) {
	        if (report.status() == ExecutionReport.Status.PARTIAL_FILL
	                || report.status() == ExecutionReport.Status.FILLED) {
	            fillHistory.computeIfAbsent(report.parentOrderId(), k -> new CopyOnWriteArrayList<>())
	                    .add(report);
	        }
	        strategy.onExecutionReport(report);
	    }
	}

	public void submitParentOrder(ParentOrderDto dto) {
		long limitScaled = Math.round(dto.limitPrice() * MarketTick.PRICE_SCALE);
		ParentOrder order = new ParentOrder(dto.parentOrderId(), dto.symbol(), dto.side(), dto.totalQty(), limitScaled,
				dto.startTimeMs(), dto.endTimeMs(), dto.boardLotSize());

		ExecutionStrategy strategy = "VWAP".equalsIgnoreCase(dto.strategyType())
				? new VwapStrategy(riskGate, DEFAULT_ASIAN_VWAP_CURVE)
				: new TwapStrategy(riskGate);

		strategy.onParentOrder(order);
		parentOrders.put(order.parentOrderId(), order);
		activeStrategies.put(order.parentOrderId(), strategy);
		fillHistory.put(order.parentOrderId(), new CopyOnWriteArrayList<>());
	}

	public void onMarketTick(MarketTickDto dto) {
		MarketTick tick = new MarketTick(dto.symbol(), Math.round(dto.bidPrice() * MarketTick.PRICE_SCALE),
				Math.round(dto.askPrice() * MarketTick.PRICE_SCALE),
				Math.round(dto.lastPrice() * MarketTick.PRICE_SCALE), dto.lastQty(), dto.timestampMs());

		tickToOrderTimer.record(() -> {
			activeStrategies.forEach((parentId, strategy) -> {
				ParentOrder parent = parentOrders.get(parentId);
				if (parent != null && parent.symbol().equals(tick.symbol())) {
					arrivalMidPrices.putIfAbsent(parentId, tick.midPrice());
					strategy.onMarketTick(tick, child -> {
					    childOrdersSentCounter.increment();
					    orderRouter.sendChildOrder(child);
					});
					/*strategy.onMarketTick(tick, child -> {
						childOrdersSentCounter.increment();
						// Phase 1 in-memory immediate fill simulator (replaced by FixOrderRouter in
						// Phase 2)
						ExecutionReport fill = new ExecutionReport(child.childOrderId(), child.parentOrderId(),
								child.qty(), child.limitPrice(), ExecutionReport.Status.FILLED, tick.timestampMs());
						fillHistory.get(parentId).add(fill);
						strategy.onExecutionReport(fill);
					});*/
				/*}
			});
		});
	}

	public void setKillSwitch(boolean active) {
		if (active) {
			riskGate.activateKillSwitch();
			killSwitchTriggerCounter.increment();
		} else {
			riskGate.resetKillSwitch();
		}
	}

	public TcaResponseDto getTca(long parentOrderId) {
		ParentOrder parent = parentOrders.get(parentOrderId);
		ExecutionStrategy strategy = activeStrategies.get(parentOrderId);
		if (parent == null || strategy == null) {
			throw new IllegalArgumentException("Unknown parentOrderId: " + parentOrderId);
		}
		long arrivalMid = arrivalMidPrices.getOrDefault(parentOrderId, 0L);
		List<ExecutionReport> fills = fillHistory.getOrDefault(parentOrderId, List.of());
		double slippageBps = TcaCalculator.slippageBps(parent.side(), arrivalMid, fills);

		return new TcaResponseDto(parentOrderId, parent.symbol(), parent.totalQty(), strategy.getFilledQty(),
				strategy.isComplete(), slippageBps);
	}
}*/

package com.trading.algo.control.service;

import com.trading.algo.control.dto.MarketTickDto;
import com.trading.algo.control.dto.ParentOrderDto;
import com.trading.algo.control.dto.TcaResponseDto;
import com.trading.algo.core.engine.AlgoDisruptorEngine;
import com.trading.algo.core.engine.LatencyRecorder;
import com.trading.algo.core.model.MarketTick;
import com.trading.algo.core.model.ParentOrder;
import com.trading.algo.core.risk.PreTradeRiskGate;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Service;

@Service
public class AlgoEngineService {

    private final AlgoDisruptorEngine engine;
    private final PreTradeRiskGate riskGate;
    private final Counter killSwitchTriggerCounter;

    public AlgoEngineService(AlgoDisruptorEngine engine,
                             PreTradeRiskGate riskGate,
                             MeterRegistry meterRegistry) {
        this.engine = engine;
        this.riskGate = riskGate;
        this.killSwitchTriggerCounter = Counter.builder("algo.risk.killswitch.triggers")
                .description("Number of times global kill switch was activated")
                .register(meterRegistry);

        Gauge.builder("algo.child.orders.routed", engine, AlgoDisruptorEngine::getChildOrdersRouted)
                .register(meterRegistry);
        Gauge.builder("algo.tick.to.order.p99.micros", engine, e -> e.getLatencySnapshot().p99Us())
                .description("Tick-to-order p99 latency in microseconds (HdrHistogram)")
                .register(meterRegistry);
        Gauge.builder("algo.tick.to.order.p999.micros", engine, e -> e.getLatencySnapshot().p999Us())
                .description("Tick-to-order p99.9 latency in microseconds (HdrHistogram)")
                .register(meterRegistry);
    }

    public void submitParentOrder(ParentOrderDto dto) {
        long limitScaled = Math.round(dto.limitPrice() * MarketTick.PRICE_SCALE);
        ParentOrder order = new ParentOrder(
                dto.parentOrderId(), dto.symbol(), dto.side(),
                dto.totalQty(), limitScaled, dto.startTimeMs(),
                dto.endTimeMs(), dto.boardLotSize()
        );
        engine.publishParentOrder(order, dto.strategyType());
    }

    public void onMarketTick(MarketTickDto dto) {
        MarketTick tick = new MarketTick(
                dto.symbol(),
                Math.round(dto.bidPrice() * MarketTick.PRICE_SCALE),
                Math.round(dto.askPrice() * MarketTick.PRICE_SCALE),
                Math.round(dto.lastPrice() * MarketTick.PRICE_SCALE),
                dto.lastQty(),
                dto.timestampMs()
        );
        engine.publishMarketTick(tick);
    }

    public void setKillSwitch(boolean active) {
        if (active) {
            riskGate.activateKillSwitch();
            killSwitchTriggerCounter.increment();
        } else {
            riskGate.resetKillSwitch();
        }
    }

    public TcaResponseDto getTca(long parentOrderId) {
        AlgoDisruptorEngine.TcaSnapshot snap = engine.getTcaSnapshot(parentOrderId);
        if (snap == null) {
            throw new IllegalArgumentException("Unknown parentOrderId: " + parentOrderId);
        }
        return new TcaResponseDto(
                snap.parentOrderId(), snap.symbol(), snap.totalQty(),
                snap.filledQty(), snap.complete(), snap.arrivalSlippageBps()
        );
    }

    public LatencyRecorder.Snapshot getLatencySnapshot() {
        return engine.getLatencySnapshot();
    }
}