package com.trading.algo.core.router;

import com.trading.algo.core.model.ExecutionReport;

@FunctionalInterface
public interface ExecutionReportListener {
    void onExecutionReport(ExecutionReport report);
}