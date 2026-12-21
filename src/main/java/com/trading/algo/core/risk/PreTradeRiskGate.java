package com.trading.algo.core.risk;

import com.trading.algo.core.model.ChildOrderRequest;

public final class PreTradeRiskGate {

 private final long maxChildQty;
 private final long maxChildNotionalScaled;
 private final long maxCollarBps; // e.g., 500 bps = 5%
 private volatile boolean killSwitchActive = false;

 public PreTradeRiskGate(long maxChildQty, long maxChildNotionalScaled, long maxCollarBps) {
     this.maxChildQty = maxChildQty;
     this.maxChildNotionalScaled = maxChildNotionalScaled;
     this.maxCollarBps = maxCollarBps;
 }

 public void activateKillSwitch() {
     this.killSwitchActive = true;
 }

 public void resetKillSwitch() {
     this.killSwitchActive = false;
 }

 public RiskDecision validate(ChildOrderRequest req, long referencePriceScaled) {
     if (killSwitchActive) {
         return RiskDecision.REJECT_KILL_SWITCH;
     }
     if (req.qty() <= 0) {
         return RiskDecision.REJECT_INVALID_QTY;
     }
     if (req.qty() > maxChildQty) {
         return RiskDecision.REJECT_MAX_QTY;
     }

     // Notional check (protect against long overflow)
     long notional = Math.multiplyExact(req.limitPrice(), req.qty());
     if (notional > maxChildNotionalScaled) {
         return RiskDecision.REJECT_MAX_NOTIONAL;
     }

     // Fat-finger price collar: |limit - ref| / ref > maxCollarBps / 10_000
     if (referencePriceScaled > 0) {
         long diff = Math.abs(req.limitPrice() - referencePriceScaled);
         if (diff * 10_000L > referencePriceScaled * maxCollarBps) {
             return RiskDecision.REJECT_PRICE_COLLAR;
         }
     }

     return RiskDecision.APPROVED;
 }
}