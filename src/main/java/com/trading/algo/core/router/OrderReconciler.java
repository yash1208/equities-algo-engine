package com.trading.algo.core.router;

import com.trading.algo.core.model.ChildOrderRequest;

@FunctionalInterface
public interface OrderReconciler {
    void requestOrderStatus(ChildOrderRequest openChildOrder);
}