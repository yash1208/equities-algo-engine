/*
 * package com.trading.algo.control.config;
 * 
 * import com.trading.algo.core.risk.PreTradeRiskGate; import
 * org.springframework.beans.factory.annotation.Value; import
 * org.springframework.context.annotation.Bean; import
 * org.springframework.context.annotation.Configuration;
 * 
 * @Configuration public class EngineConfig {
 * 
 * @Bean public PreTradeRiskGate preTradeRiskGate(
 * 
 * @Value("${algo.risk.max-child-qty}") long maxChildQty,
 * 
 * @Value("${algo.risk.max-child-notional-scaled}") long maxNotionalScaled,
 * 
 * @Value("${algo.risk.max-collar-bps}") long maxCollarBps) { return new
 * PreTradeRiskGate(maxChildQty, maxNotionalScaled, maxCollarBps); } }
 */

/*package com.trading.algo.control.config;

import com.trading.algo.core.engine.AlgoDisruptorEngine;
import com.trading.algo.core.model.ExecutionReport;
import com.trading.algo.core.risk.PreTradeRiskGate;
import com.trading.algo.core.router.FixOrderRouter;
import com.trading.algo.core.router.OrderRouter;
import com.trading.algo.core.router.SessionStateListener;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

@Configuration
public class EngineConfig {

    @Bean
    public PreTradeRiskGate preTradeRiskGate(
            @Value("${algo.risk.max-child-qty}") long maxChildQty,
            @Value("${algo.risk.max-child-notional-scaled}") long maxNotionalScaled,
            @Value("${algo.risk.max-collar-bps}") long maxCollarBps) {
        return new PreTradeRiskGate(maxChildQty, maxNotionalScaled, maxCollarBps);
    }

    @Bean(initMethod = "start", destroyMethod = "shutdown")
    public AlgoDisruptorEngine algoDisruptorEngine(
            PreTradeRiskGate riskGate,
            Optional<FixOrderRouter> fixOrderRouter) {

        AtomicReference<AlgoDisruptorEngine> engineRef = new AtomicReference<>();

        OrderRouter router;
        if (fixOrderRouter.isPresent()) {
            FixOrderRouter fixRouter = fixOrderRouter.get();
            fixRouter.setReportListener(report -> engineRef.get().publishExecutionReport(report));
            fixRouter.setSessionStateListener(new SessionStateListener() {
				
				@Override
				public void onSessionReconnected() {
					engineRef.get().publishSessionDisconnected();
				}
				
				@Override
				public void onSessionDisconnected() {
					engineRef.get().publishSessionReconnected();
				}
			});
            AlgoDisruptorEngine engine = new AlgoDisruptorEngine(riskGate, fixRouter, fixRouter);
            router = fixRouter;
        } else {
            // In-memory loopback fallback when algo.fix.enabled=false
            router = child -> engineRef.get().publishExecutionReport(new ExecutionReport(
                    child.childOrderId(), child.parentOrderId(),
                    child.qty(), child.limitPrice(),
                    ExecutionReport.Status.FILLED, System.currentTimeMillis()
            ));
        }

        AlgoDisruptorEngine engine = new AlgoDisruptorEngine(riskGate, router);
        
        engineRef.set(engine);
        return engine;
    }
}*/

package com.trading.algo.control.config;

import com.trading.algo.core.engine.AlgoDisruptorEngine;
import com.trading.algo.core.model.ExecutionReport;
import com.trading.algo.core.risk.PreTradeRiskGate;
import com.trading.algo.core.router.FixOrderRouter;
import com.trading.algo.core.router.OrderReconciler;
import com.trading.algo.core.router.OrderRouter;
import com.trading.algo.core.router.SessionStateListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

@Configuration
public class EngineConfig {

    @Bean
    public PreTradeRiskGate preTradeRiskGate(
            @Value("${algo.risk.max-child-qty}") long maxChildQty,
            @Value("${algo.risk.max-child-notional-scaled}") long maxNotionalScaled,
            @Value("${algo.risk.max-collar-bps}") long maxCollarBps) {
        return new PreTradeRiskGate(maxChildQty, maxNotionalScaled, maxCollarBps);
    }

    @Bean(initMethod = "start", destroyMethod = "shutdown")
    public AlgoDisruptorEngine algoDisruptorEngine(
            PreTradeRiskGate riskGate,
            Optional<FixOrderRouter> fixOrderRouter) {

        AtomicReference<AlgoDisruptorEngine> engineRef = new AtomicReference<>();

        OrderRouter router;
        OrderReconciler reconciler;

        if (fixOrderRouter.isPresent()) {
            FixOrderRouter fixRouter = fixOrderRouter.get();
            fixRouter.setReportListener(report -> engineRef.get().publishExecutionReport(report));
            fixRouter.setSessionStateListener(new SessionStateListener() {
                @Override
                public void onSessionDisconnected() {
                    engineRef.get().publishSessionDisconnected();
                }

                @Override
                public void onSessionReconnected() {
                    engineRef.get().publishSessionReconnected();
                }
            });
            router = fixRouter;
            reconciler = fixRouter;
        } else {
            // In-memory fallback when algo.fix.enabled=false:
            // Dispatch asynchronously so the Disruptor consumer thread never blocks on its own RingBuffer.
            router = child -> CompletableFuture.runAsync(() ->
                    engineRef.get().publishExecutionReport(new ExecutionReport(
                            child.childOrderId(), child.parentOrderId(),
                            child.qty(), child.limitPrice(),
                            ExecutionReport.Status.FILLED, System.currentTimeMillis()
                    ))
            );
            reconciler = openChild -> {};
        }

        AlgoDisruptorEngine engine = new AlgoDisruptorEngine(riskGate, router, reconciler);
        engineRef.set(engine);
        return engine;
    }
}