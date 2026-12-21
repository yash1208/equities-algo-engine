package com.trading.algo.core.model;

public record ChildOrderRequest(
     long childOrderId,
     long parentOrderId,
     String symbol,
     Side side,
     long limitPrice,
     long qty,
     long createdTimeMs
) {}