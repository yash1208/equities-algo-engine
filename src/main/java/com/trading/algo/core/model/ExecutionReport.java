package com.trading.algo.core.model;

public record ExecutionReport(
     long childOrderId,
     long parentOrderId,
     long filledQty,
     long fillPrice,     // scaled by 10_000
     Status status,
     long timestampMs
) {
 public enum Status {
     NEW, PARTIAL_FILL, FILLED, CANCELED, REJECTED
 }
}