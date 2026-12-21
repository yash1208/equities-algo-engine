// MarketTickDto.java
package com.trading.algo.control.dto;

public record MarketTickDto(
        String symbol,
        double bidPrice,
        double askPrice,
        double lastPrice,
        long lastQty,
        long timestampMs
) {}