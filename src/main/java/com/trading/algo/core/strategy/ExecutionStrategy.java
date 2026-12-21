package com.trading.algo.core.strategy;

import com.trading.algo.core.model.ExecutionReport;
import com.trading.algo.core.model.MarketTick;
import com.trading.algo.core.model.ParentOrder;
import com.trading.algo.core.router.OrderRouter;

public interface ExecutionStrategy {
	void onParentOrder(ParentOrder order);

	void onMarketTick(MarketTick tick, OrderRouter router);

	void onExecutionReport(ExecutionReport report);

	long getFilledQty();

	boolean isComplete();
}