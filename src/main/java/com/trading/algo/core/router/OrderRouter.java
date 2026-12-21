package com.trading.algo.core.router;

import com.trading.algo.core.model.ChildOrderRequest;

public interface OrderRouter {
 void sendChildOrder(ChildOrderRequest request);
}