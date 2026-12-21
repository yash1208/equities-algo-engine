package com.trading.algo.core.engine;

import com.trading.algo.core.model.ExecutionReport;
import com.trading.algo.core.model.MarketTick;
import com.trading.algo.core.model.ParentOrder;

public final class AlgoEvent {

	public enum Type {
		PARENT_ORDER, MARKET_TICK, EXECUTION_REPORT, SESSION_DISCONNECTED, SESSION_RECONNECTED
	}

	public Type type;
	public long enqueueTimeNs;

	// Payload references (cleared after processing to avoid retaining references)
	public ParentOrder parentOrder;
	public String strategyType;
	public MarketTick marketTick;
	public ExecutionReport executionReport;

	public void clear() {
		this.type = null;
		this.enqueueTimeNs = 0L;
		this.parentOrder = null;
		this.strategyType = null;
		this.marketTick = null;
		this.executionReport = null;
	}
}