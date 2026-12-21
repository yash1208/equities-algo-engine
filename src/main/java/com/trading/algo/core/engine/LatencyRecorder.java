package com.trading.algo.core.engine;

import org.HdrHistogram.Histogram;
import org.HdrHistogram.Recorder;

public final class LatencyRecorder {

	public record Snapshot(long sampleCount, double p50Us, double p99Us, double p999Us, double maxUs) {
	}

	// 3 significant value digits, tracking 1 ns up to 10 seconds
	private final Recorder recorder = new Recorder(1L, 10_000_000_000L, 3);
	private final Histogram accumulated = new Histogram(1L, 10_000_000_000L, 3);

	public void recordNanos(long latencyNs) {
		if (latencyNs > 0) {
			recorder.recordValue(Math.min(latencyNs, 10_000_000_000L));
		}
	}

	public synchronized Snapshot snapshot() {
		Histogram interval = recorder.getIntervalHistogram();
		accumulated.add(interval);

		if (accumulated.getTotalCount() == 0) {
			return new Snapshot(0, 0.0, 0.0, 0.0, 0.0);
		}
		return new Snapshot(accumulated.getTotalCount(), accumulated.getValueAtPercentile(50.0) / 1_000.0,
				accumulated.getValueAtPercentile(99.0) / 1_000.0, accumulated.getValueAtPercentile(99.9) / 1_000.0,
				accumulated.getMaxValue() / 1_000.0);
	}
	
	public synchronized void reset() {
	    recorder.reset();
	    accumulated.reset();
	}
}