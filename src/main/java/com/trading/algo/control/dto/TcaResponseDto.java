// TcaResponseDto.java
package com.trading.algo.control.dto;

public record TcaResponseDto(
        long parentOrderId,
        String symbol,
        long totalQty,
        long filledQty,
        boolean complete,
        double arrivalSlippageBps
) {}