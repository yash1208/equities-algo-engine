package com.trading.algo.core.strategy;

import com.trading.algo.core.model.*;
import com.trading.algo.core.risk.PreTradeRiskGate;
import com.trading.algo.core.risk.RiskDecision;
import com.trading.algo.core.router.OrderRouter;
import com.trading.algo.core.rules.AsianMarketRules;

import java.util.concurrent.atomic.AtomicLong;

public final class TwapStrategy implements ExecutionStrategy {

	private final PreTradeRiskGate riskGate;
	private final AtomicLong childIdSeq = new AtomicLong(1);

	private ParentOrder parentOrder;
	private long sentQty = 0;
	private long filledQty = 0;

	public TwapStrategy(PreTradeRiskGate riskGate) {
		this.riskGate = riskGate;
	}

	@Override
	public void onParentOrder(ParentOrder order) {
		this.parentOrder = order;
		this.sentQty = 0;
		this.filledQty = 0;
	}

	@Override
	public void onMarketTick(MarketTick tick, OrderRouter router) {
		if (parentOrder == null || isComplete() || !tick.symbol().equals(parentOrder.symbol())) {
			return;
		}
		if (tick.timestampMs() < parentOrder.startTimeMs()) {
			return;
		}

		long duration = Math.max(1L, parentOrder.endTimeMs() - parentOrder.startTimeMs());
		long elapsed = Math.min(duration, tick.timestampMs() - parentOrder.startTimeMs());

		// Cumulative target quantity at this timestamp
		long targetCumQty = (parentOrder.totalQty() * elapsed) / duration;
		long deficit = targetCumQty - sentQty;

		long sliceQty = AsianMarketRules.roundDownToBoardLot(deficit, parentOrder.boardLotSize());
		long remaining = parentOrder.totalQty() - sentQty;

		// Flush final remaining quantity at or past endTimeMs
		if (tick.timestampMs() >= parentOrder.endTimeMs() && remaining > 0) {
			sliceQty = AsianMarketRules.roundDownToBoardLot(remaining, parentOrder.boardLotSize());
		}
		if (sliceQty <= 0) {
			return;
		}

		// Cross the spread up to the parent limit price
		long rawPrice = (parentOrder.side() == Side.BUY) ? Math.min(tick.askPrice(), parentOrder.limitPrice())
				: Math.max(tick.bidPrice(), parentOrder.limitPrice());
		long validPrice = AsianMarketRules.roundToValidTick(rawPrice, parentOrder.side());

		ChildOrderRequest child = new ChildOrderRequest(childIdSeq.getAndIncrement(), parentOrder.parentOrderId(),
				parentOrder.symbol(), parentOrder.side(), validPrice, sliceQty, tick.timestampMs());

		if (riskGate.validate(child, tick.midPrice()) == RiskDecision.APPROVED) {
			sentQty += sliceQty;
			router.sendChildOrder(child);
		}
	}

	@Override
	public void onExecutionReport(ExecutionReport report) {
		if (report.status() == ExecutionReport.Status.PARTIAL_FILL
				|| report.status() == ExecutionReport.Status.FILLED) {
			filledQty += report.filledQty();
		} else if (report.status() == ExecutionReport.Status.REJECTED
				|| report.status() == ExecutionReport.Status.CANCELED) {
			// Release unfilled quantity back to schedule
			sentQty = Math.max(filledQty, sentQty - report.filledQty());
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