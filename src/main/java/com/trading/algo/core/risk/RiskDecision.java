package com.trading.algo.core.risk;

public enum RiskDecision {
 APPROVED,
 REJECT_KILL_SWITCH,
 REJECT_INVALID_QTY,
 REJECT_MAX_QTY,
 REJECT_MAX_NOTIONAL,
 REJECT_PRICE_COLLAR
}