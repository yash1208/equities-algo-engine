package com.trading.algo.core.strategy;

import com.trading.algo.core.model.*;
import com.trading.algo.core.risk.PreTradeRiskGate;
import com.trading.algo.core.risk.RiskDecision;
import com.trading.algo.core.router.OrderRouter;
import com.trading.algo.core.rules.AsianMarketRules;

import java.util.concurrent.atomic.AtomicLong;

public final class VwapStrategy implements ExecutionStrategy {

	private final PreTradeRiskGate riskGate;
	private final double[] cumulativeVolumeCurve; // monotonic values ending at 1.0
	private final AtomicLong childIdSeq = new AtomicLong(100_000);

	private ParentOrder parentOrder;
	private long sentQty = 0;
	private long filledQty = 0;

	/**
	 * @param bucketWeights historical volume weights per time bucket (e.g., {0.30,
	 *                      0.15, 0.15, 0.40})
	 */
	public VwapStrategy(PreTradeRiskGate riskGate, double[] bucketWeights) {
		this.riskGate = riskGate;
		this.cumulativeVolumeCurve = normalizeToCumulative(bucketWeights);
	}

	private static double[] normalizeToCumulative(double[] weights) {
		double sum = 0.0;
		for (double w : weights)
			sum += w;
		double[] cum = new double[weights.length];
		double running = 0.0;
		for (int i = 0; i < weights.length; i++) {
			running += weights[i] / sum;
			cum[i] = running;
		}
		cum[cum.length - 1] = 1.0;
		return cum;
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

		int buckets = cumulativeVolumeCurve.length;
		int bucketIdx = (int) Math.min(buckets - 1, (elapsed * buckets) / duration);
		long targetCumQty = Math.round(parentOrder.totalQty() * cumulativeVolumeCurve[bucketIdx]);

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
			router.sendChildOrder(child);
		}
	}

	@Override
	public void onExecutionReport(ExecutionReport report) {
		if (report.status() == ExecutionReport.Status.PARTIAL_FILL
				|| report.status() == ExecutionReport.Status.FILLED) {
			filledQty += report.filledQty();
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