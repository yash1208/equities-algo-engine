package com.trading.algo.core.engine;

import com.lmax.disruptor.RingBuffer;
import com.lmax.disruptor.YieldingWaitStrategy;
import com.lmax.disruptor.dsl.Disruptor;
import com.lmax.disruptor.dsl.ProducerType;
import com.trading.algo.core.model.*;
import com.trading.algo.core.risk.PreTradeRiskGate;
import com.trading.algo.core.router.OrderReconciler;
import com.trading.algo.core.router.OrderRouter;
import com.trading.algo.core.strategy.ExecutionStrategy;
import com.trading.algo.core.strategy.PovStrategy;
import com.trading.algo.core.strategy.TwapStrategy;
import com.trading.algo.core.strategy.VwapStrategy;
import com.trading.algo.core.tca.TcaCalculator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;

public final class AlgoDisruptorEngine {

	public record TcaSnapshot(long parentOrderId, String symbol, long totalQty, long filledQty, boolean complete,
			double arrivalSlippageBps) {
	}

	public enum SessionState {
		CONNECTED, DISCONNECTED, RECONCILING
	}

	private static final double DEFAULT_POV_RATE = 0.10; // 10% participation

	private final OrderReconciler orderReconciler;
	private final Map<Long, ChildOrderRequest> openChildOrders = new HashMap<>();
	private final java.util.Set<Long> terminalChildIds = new java.util.HashSet<>();
	private volatile SessionState sessionState = SessionState.CONNECTED;

	private static final int RING_BUFFER_SIZE = 1 << 14; // 16,384 slots (must be power of 2)
	private static final double[] DEFAULT_ASIAN_VWAP_CURVE = { 0.30, 0.15, 0.15, 0.40 };

	private final PreTradeRiskGate riskGate;
	private final OrderRouter orderRouter;
	private final LatencyRecorder latencyRecorder = new LatencyRecorder();
	private final AtomicLong childOrdersRouted = new AtomicLong(0);

	// Owned exclusively by the single Disruptor consumer thread (no locks needed)
	private final Map<Long, ParentOrder> parentOrders = new HashMap<>();
	private final Map<Long, ExecutionStrategy> activeStrategies = new HashMap<>();
	private final Map<Long, Long> arrivalMidPrices = new HashMap<>();
	private final Map<Long, List<ExecutionReport>> fillHistory = new HashMap<>();

	// Lock-free read view for cold-path REST /tca queries
	private final Map<Long, TcaSnapshot> tcaSnapshots = new ConcurrentHashMap<>();

	private final Disruptor<AlgoEvent> disruptor;
	private RingBuffer<AlgoEvent> ringBuffer;

	/*public AlgoDisruptorEngine(PreTradeRiskGate riskGate, OrderRouter orderRouter) {
		this.riskGate = riskGate;
		this.orderRouter = orderRouter;

		ThreadFactory coreThreadFactory = r -> {
			Thread t = new Thread(r, "algo-core-event-loop");
			t.setDaemon(true);
			return t;
		};

		// ProducerType.MULTI: HTTP threads + QuickFIX/J I/O thread publish
		// concurrently.
		// YieldingWaitStrategy balances low latency with dev-machine CPU usage
		// (swap for BusySpinWaitStrategy on pinned production cores).
		this.disruptor = new Disruptor<>(AlgoEvent::new, RING_BUFFER_SIZE, coreThreadFactory, ProducerType.MULTI,
				new YieldingWaitStrategy());
		this.disruptor.handleEventsWith(this::onEvent);
	}*/
	
	public AlgoDisruptorEngine(PreTradeRiskGate riskGate, OrderRouter orderRouter) {
	    this(riskGate, orderRouter, openChild -> {});
	}

	public AlgoDisruptorEngine(PreTradeRiskGate riskGate, OrderRouter orderRouter, OrderReconciler orderReconciler) {
		this.riskGate = riskGate;
		this.orderRouter = orderRouter;
		this.orderReconciler = orderReconciler;

		ThreadFactory coreThreadFactory = r -> {
			Thread t = new Thread(r, "algo-core-event-loop");
			t.setDaemon(true);
			return t;
		};

		// ProducerType.MULTI: HTTP threads + QuickFIX/J I/O thread publish
		// concurrently.
		// YieldingWaitStrategy balances low latency with dev-machine CPU usage
		// (swap for BusySpinWaitStrategy on pinned production cores).
		this.disruptor = new Disruptor<>(AlgoEvent::new, RING_BUFFER_SIZE, coreThreadFactory, ProducerType.MULTI,
				new YieldingWaitStrategy());
		this.disruptor.handleEventsWith(this::onEvent);
	}

	public void start() {
		this.ringBuffer = disruptor.start();
	}

	public void shutdown() {
		disruptor.shutdown();
	}

	// ==================== Non-Blocking Publishers ====================

	public void publishParentOrder(ParentOrder order, String strategyType) {
		ringBuffer.publishEvent((event, seq) -> {
			event.type = AlgoEvent.Type.PARENT_ORDER;
			event.enqueueTimeNs = System.nanoTime();
			event.parentOrder = order;
			event.strategyType = strategyType;
		});
	}

	public void publishMarketTick(MarketTick tick) {
		ringBuffer.publishEvent((event, seq) -> {
			event.type = AlgoEvent.Type.MARKET_TICK;
			event.enqueueTimeNs = System.nanoTime();
			event.marketTick = tick;
		});
	}

	public void publishExecutionReport(ExecutionReport report) {
		ringBuffer.publishEvent((event, seq) -> {
			event.type = AlgoEvent.Type.EXECUTION_REPORT;
			event.enqueueTimeNs = System.nanoTime();
			event.executionReport = report;
		});
	}

	public void publishSessionDisconnected() {
		ringBuffer.publishEvent((event, seq) -> {
			event.type = AlgoEvent.Type.SESSION_DISCONNECTED;
			event.enqueueTimeNs = System.nanoTime();
		});
	}

	public void publishSessionReconnected() {
		ringBuffer.publishEvent((event, seq) -> {
			event.type = AlgoEvent.Type.SESSION_RECONNECTED;
			event.enqueueTimeNs = System.nanoTime();
		});
	}

	public SessionState getSessionState() {
		return sessionState;
	}

	// ==================== Single-Threaded Consumer ====================

	private void onEvent(AlgoEvent event, long sequence, boolean endOfBatch) {
		try {
			switch (event.type) {
			case PARENT_ORDER -> handleParentOrder(event.parentOrder, event.strategyType);
			case MARKET_TICK -> handleMarketTick(event.marketTick, event.enqueueTimeNs);
			case EXECUTION_REPORT -> handleExecutionReport(event.executionReport);
			case SESSION_DISCONNECTED -> handleSessionDisconnected();
			case SESSION_RECONNECTED -> handleSessionReconnected();
			}
		} finally {
			event.clear();
		}
	}

	private void handleParentOrder(ParentOrder order, String strategyType) {
		ExecutionStrategy strategy;
		if ("VWAP".equalsIgnoreCase(strategyType)) {
			strategy = new VwapStrategy(riskGate, DEFAULT_ASIAN_VWAP_CURVE);
		} else if ("POV".equalsIgnoreCase(strategyType)) {
			strategy = new PovStrategy(riskGate, DEFAULT_POV_RATE);
		} else {
			strategy = new TwapStrategy(riskGate);
		}

		strategy.onParentOrder(order);
		parentOrders.put(order.parentOrderId(), order);
		activeStrategies.put(order.parentOrderId(), strategy);
		fillHistory.put(order.parentOrderId(), new ArrayList<>());
		updateTcaSnapshot(order.parentOrderId());
	}

	private void handleMarketTick(MarketTick tick, long enqueueTimeNs) {
		if (sessionState != SessionState.CONNECTED) {
			return; // Algo paused during disconnect or reconciliation
		}

		for (Map.Entry<Long, ExecutionStrategy> entry : activeStrategies.entrySet()) {
			long parentId = entry.getKey();
			ExecutionStrategy strategy = entry.getValue();
			ParentOrder parent = parentOrders.get(parentId);

			if (parent != null && !strategy.isComplete() && parent.symbol().equals(tick.symbol())) {
				arrivalMidPrices.putIfAbsent(parentId, tick.midPrice());
				strategy.onMarketTick(tick, child -> {
					orderRouter.sendChildOrder(child);
					childOrdersRouted.incrementAndGet();
					latencyRecorder.recordNanos(System.nanoTime() - enqueueTimeNs);
				});
			}
		}
	}

	private void handleExecutionReport(ExecutionReport report) {
		if (terminalChildIds.contains(report.childOrderId())) {
			return; // Idempotency guard against duplicate reconciled reports
		}

		ExecutionStrategy strategy = activeStrategies.get(report.parentOrderId());
		if (strategy == null) {
			return;
		}
		if (report.status() == ExecutionReport.Status.PARTIAL_FILL
				|| report.status() == ExecutionReport.Status.FILLED) {
			fillHistory.get(report.parentOrderId()).add(report);
		}
		if (report.status() == ExecutionReport.Status.FILLED || report.status() == ExecutionReport.Status.CANCELED
				|| report.status() == ExecutionReport.Status.REJECTED) {
			openChildOrders.remove(report.childOrderId());
			terminalChildIds.add(report.childOrderId());
		}
		strategy.onExecutionReport(report);
		updateTcaSnapshot(report.parentOrderId());

		// Resume slicing once all in-flight child orders are reconciled
		if (sessionState == SessionState.RECONCILING && openChildOrders.isEmpty()) {
			sessionState = SessionState.CONNECTED;
		}
	}

	private void handleSessionDisconnected() {
		this.sessionState = SessionState.DISCONNECTED;
	}

	private void handleSessionReconnected() {
		if (openChildOrders.isEmpty()) {
			this.sessionState = SessionState.CONNECTED;
			return;
		}
		this.sessionState = SessionState.RECONCILING;
		for (ChildOrderRequest openChild : openChildOrders.values()) {
			orderReconciler.requestOrderStatus(openChild);
		}
	}

	private void updateTcaSnapshot(long parentOrderId) {
		ParentOrder parent = parentOrders.get(parentOrderId);
		ExecutionStrategy strategy = activeStrategies.get(parentOrderId);
		if (parent == null || strategy == null) {
			return;
		}
		long arrivalMid = arrivalMidPrices.getOrDefault(parentOrderId, 0L);
		List<ExecutionReport> fills = fillHistory.getOrDefault(parentOrderId, List.of());
		double slippage = TcaCalculator.slippageBps(parent.side(), arrivalMid, fills);

		tcaSnapshots.put(parentOrderId, new TcaSnapshot(parentOrderId, parent.symbol(), parent.totalQty(),
				strategy.getFilledQty(), strategy.isComplete(), slippage));
	}

	// ==================== Cold-Path Read Methods ====================

	public TcaSnapshot getTcaSnapshot(long parentOrderId) {
		return tcaSnapshots.get(parentOrderId);
	}

	public LatencyRecorder.Snapshot getLatencySnapshot() {
		return latencyRecorder.snapshot();
	}

	public long getChildOrdersRouted() {
		return childOrdersRouted.get();
	}
	
	public void resetLatencyStats() {
	    latencyRecorder.reset();
	}
}