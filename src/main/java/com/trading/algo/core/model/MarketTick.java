package com.trading.algo.core.model;

public record MarketTick(
     String symbol,
     long bidPrice,      // scaled by 10_000
     long askPrice,      // scaled by 10_000
     long lastPrice,     // scaled by 10_000
     long lastQty,
     long timestampMs
) {
 public static final long PRICE_SCALE = 10_000L;

 public long midPrice() {
     return (bidPrice + askPrice) / 2;
 }
}