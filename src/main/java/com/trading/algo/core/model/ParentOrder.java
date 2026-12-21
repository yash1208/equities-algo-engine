package com.trading.algo.core.model;

public record ParentOrder(
     long parentOrderId,
     String symbol,
     Side side,
     long totalQty,
     long limitPrice,    // scaled by 10_000
     long startTimeMs,
     long endTimeMs,
     int boardLotSize    // e.g., 100 shares for HKEX / SGX
) {}