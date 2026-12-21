package com.trading.algo.benchmark;

import com.trading.algo.core.model.*;
import com.trading.algo.core.risk.PreTradeRiskGate;
import com.trading.algo.core.strategy.TwapStrategy;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

import java.util.concurrent.TimeUnit;

@BenchmarkMode(Mode.SampleTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Thread)
public class AlgoHotPathBenchmark {

    private static final long SCALE = MarketTick.PRICE_SCALE;

    private PreTradeRiskGate riskGate;
    private TwapStrategy twap;
    private MarketTick tick;
    private long currentTimeMs;

    @Setup(Level.Iteration)
    public void setup() {
        riskGate = new PreTradeRiskGate(10_000, 10_000L * 500 * SCALE, 500);
        twap = new TwapStrategy(riskGate);
        twap.onParentOrder(new ParentOrder(
                1L, "0700.HK", Side.BUY, 1_000_000_000L, 385 * SCALE, 0L, 1_000_000_000L, 100
        ));
        currentTimeMs = 100L;
        tick = new MarketTick("0700.HK", 379_8000L, 380_0000L, 380_0000L, 500, currentTimeMs);
    }

    @Benchmark
    public void tickToRiskValidatedChildOrder(Blackhole bh) {
        currentTimeMs += 100L;
        MarketTick nextTick = new MarketTick(
                tick.symbol(), tick.bidPrice(), tick.askPrice(), tick.lastPrice(), tick.lastQty(), currentTimeMs
        );
        twap.onMarketTick(nextTick, bh::consume);
    }

    public static void main(String[] args) throws Exception {
        Options opt = new OptionsBuilder()
                .include(AlgoHotPathBenchmark.class.getSimpleName())
                .build();
        new Runner(opt).run();
    }
}