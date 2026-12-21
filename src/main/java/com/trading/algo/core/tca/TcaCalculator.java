package com.trading.algo.core.tca;

import com.trading.algo.core.model.ExecutionReport;
import com.trading.algo.core.model.Side;

import java.util.List;

public final class TcaCalculator {

	private TcaCalculator() {
	}

	/**
	 * Calculates execution slippage in basis points (bps) against a benchmark price
	 * (e.g., arrival mid-price or interval market VWAP). Positive bps = unfavorable
	 * slippage (paid more on BUY / received less on SELL).
	 */
	public static double slippageBps(Side side, long benchmarkPriceScaled, List<ExecutionReport> fills) {
		long totalNotional = 0;
		long totalQty = 0;

		for (ExecutionReport fill : fills) {
			totalNotional += fill.fillPrice() * fill.filledQty();
			totalQty += fill.filledQty();
		}
		if (totalQty == 0 || benchmarkPriceScaled <= 0) {
			return 0.0;
		}

		double avgFillPrice = (double) totalNotional / totalQty;
		double diff = (side == Side.BUY) ? (avgFillPrice - benchmarkPriceScaled)
				: (benchmarkPriceScaled - avgFillPrice);

		return (diff / benchmarkPriceScaled) * 10_000.0;
	}
}