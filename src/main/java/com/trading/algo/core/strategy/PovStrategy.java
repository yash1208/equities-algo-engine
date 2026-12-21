package com.trading.algo.core.strategy;

import com.trading.algo.core.model.*;
import com.trading.algo.core.risk.PreTradeRiskGate;
import com.trading.algo.core.risk.RiskDecision;
import com.trading.algo.core.router.OrderRouter;
import com.trading.algo.core.rules.AsianMarketRules;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

public final class PovStrategy implements ExecutionStrategy {

	private final PreTradeRiskGate riskGate;
	private final double participationRate; // e.g., 0.10 = 10% of live market volume
	private final AtomicLong childIdSeq = new AtomicLong(200_000);
	private final Map<Long, Long> openChildQty = new HashMap<>();

	private ParentOrder parentOrder;
	private long observedMarketVolume = 0;
	private long sentQty = 0;
	private long filledQty = 0;

	public PovStrategy(PreTradeRiskGate riskGate, double participationRate) {
		if (participationRate <= 0.0 || participationRate > 1.0) {
			throw new IllegalArgumentException("participationRate must be in (0.0, 1.0]");
		}
		this.riskGate = riskGate;
		this.participationRate = participationRate;
	}

	@Override
	public void onParentOrder(ParentOrder order) {
		this.parentOrder = order;
		this.observedMarketVolume = 0;
		this.sentQty = 0;
		this.filledQty = 0;
		this.openChildQty.clear();
	}

	@Override
	public void onMarketTick(MarketTick tick, OrderRouter router) {
		if (parentOrder == null || isComplete() || !tick.symbol().equals(parentOrder.symbol())) {
			return;
		}
		if (tick.timestampMs() < parentOrder.startTimeMs() || tick.timestampMs() > parentOrder.endTimeMs()) {
			return;
		}

		if (tick.lastQty() > 0) {
			observedMarketVolume += tick.lastQty();
		}

		long targetCumQty = Math.min(parentOrder.totalQty(), Math.round(observedMarketVolume * participationRate));
		long deficit = targetCumQty - sentQty;
		long sliceQty = AsianMarketRules.roundDownToBoardLot(deficit, parentOrder.boardLotSize());

		if (sliceQty <= 0) {
			return;
		}

		long rawPrice = (parentOrder.side() == Side.BUY) ? Math.min(tick.askPrice(), parentOrder.limitPrice())
				: Math.max(tick.bidPrice(), parentOrder.limitPrice());
		long validPrice = AsianMarketRules.roundToValidTick(rawPrice, parentOrder.side());

		ChildOrderRequest child = new ChildOrderRequest(childIdSeq.getAndIncrement(), parentOrder.parentOrderId(),
				parentOrder.symbol(), parentOrder.side(), validPrice, sliceQty, tick.timestampMs());

		if (riskGate.validate(child, tick.midPrice()) == RiskDecision.APPROVED) {
			sentQty += sliceQty;
			openChildQty.put(child.childOrderId(), sliceQty);
			router.sendChildOrder(child);
		}
	}

	@Override
	public void onExecutionReport(ExecutionReport report) {
		long openQty = openChildQty.getOrDefault(report.childOrderId(), 0L);

		if (report.status() == ExecutionReport.Status.PARTIAL_FILL
				|| report.status() == ExecutionReport.Status.FILLED) {
			filledQty += report.filledQty();
			long remaining = Math.max(0L, openQty - report.filledQty());
			if (remaining == 0L || report.status() == ExecutionReport.Status.FILLED) {
				openChildQty.remove(report.childOrderId());
			} else {
				openChildQty.put(report.childOrderId(), remaining);
			}
		} else if (report.status() == ExecutionReport.Status.REJECTED
				|| report.status() == ExecutionReport.Status.CANCELED) {
			// Release unfilled child quantity back to the POV schedule
			sentQty = Math.max(filledQty, sentQty - openQty);
			openChildQty.remove(report.childOrderId());
		}
	}

	@Override
	public long getFilledQty() {
		return filledQty;
	}

	@Override
	public boolean isComplete() {
		return parentOrder != null && filledQty >= parentOrder.totalQty();
	}
}