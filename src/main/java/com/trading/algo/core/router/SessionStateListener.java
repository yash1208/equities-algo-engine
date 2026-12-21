package com.trading.algo.core.router;

public interface SessionStateListener {
	void onSessionDisconnected();

	void onSessionReconnected();
}