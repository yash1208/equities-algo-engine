package com.trading.algo.control.dto;

import com.trading.algo.core.model.Side;

public record ParentOrderDto(
        long parentOrderId,
        String symbol,
        Side side,
        long totalQty,
        double limitPrice,     // converted to fixed-point long at the boundary
        long startTimeMs,
        long endTimeMs,
        int boardLotSize,
        String strategyType    // "TWAP" or "VWAP"
) {}