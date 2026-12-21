package com.trading.algo.core.rules;

import com.trading.algo.core.model.MarketTick;
import com.trading.algo.core.model.Side;

public final class AsianMarketRules {

    private static final long SCALE = MarketTick.PRICE_SCALE;

    private AsianMarketRules() {}

    /**
     * Rounds quantity down to the nearest board lot (e.g., 100 shares).
     * If remaining quantity is smaller than a board lot, returns 0 (odd-lot suppression).
     */
    public static long roundDownToBoardLot(long qty, int boardLotSize) {
        if (qty <= 0 || boardLotSize <= 0) {
            return 0;
        }
        return (qty / boardLotSize) * boardLotSize;
    }

    /**
     * Simplified HKEX-style dynamic tick table (prices scaled by 10_000).
     */
    public static long tickSizeForPrice(long priceScaled) {
        if (priceScaled < 10 * SCALE)   return 100L;    // 0.01
        if (priceScaled < 20 * SCALE)   return 200L;    // 0.02
        if (priceScaled < 100 * SCALE)  return 500L;    // 0.05
        if (priceScaled < 200 * SCALE)  return 1_000L;  // 0.10
        if (priceScaled < 500 * SCALE)  return 2_000L;  // 0.20
        return 5_000L;                                  // 0.50
    }

    /**
     * Rounds a price conservatively to the valid exchange tick:
     * BUY rounds down (never overpay); SELL rounds up (never undersell).
     */
    public static long roundToValidTick(long priceScaled, Side side) {
        long tick = tickSizeForPrice(priceScaled);
        long remainder = priceScaled % tick;
        if (remainder == 0) {
            return priceScaled;
        }
        return (side == Side.BUY)
                ? priceScaled - remainder
                : priceScaled + (tick - remainder);
    }
}