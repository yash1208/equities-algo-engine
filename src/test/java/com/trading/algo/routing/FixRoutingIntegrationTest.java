package com.trading.algo.routing;

import com.trading.algo.core.model.*;
import com.trading.algo.core.risk.PreTradeRiskGate;
import com.trading.algo.core.router.FixOrderRouter;
import com.trading.algo.core.strategy.TwapStrategy;
import com.trading.algo.core.tca.TcaCalculator;
import com.trading.algo.simulator.LocalExchangeSimulator;
import org.junit.jupiter.api.Test;
import quickfix.*;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class FixRoutingIntegrationTest {

	private static final long SCALE = MarketTick.PRICE_SCALE;

	@Test
	void twapRoutesChildOrdersOverFix44AndReceivesFills() throws Exception {
		String acceptorCfg = """
				[DEFAULT]
				ConnectionType=acceptor
				StartTime=00:00:00
				EndTime=23:59:59
				ResetOnLogon=Y
				UseDataDictionary=N
				[SESSION]
				BeginString=FIX.4.4
				SenderCompID=ASIA_EXCHANGE
				TargetCompID=ALGO_ENGINE
				SocketAcceptPort=19876
				""";

		String initiatorCfg = """
				[DEFAULT]
				ConnectionType=initiator
				StartTime=00:00:00
				EndTime=23:59:59
				HeartBtInt=30
				ReconnectInterval=2
				ResetOnLogon=Y
				UseDataDictionary=N
				[SESSION]
				BeginString=FIX.4.4
				SenderCompID=ALGO_ENGINE
				TargetCompID=ASIA_EXCHANGE
				SocketConnectHost=127.0.0.1
				SocketConnectPort=19876
				""";

		SessionSettings acceptorSettings = new SessionSettings(
				new ByteArrayInputStream(acceptorCfg.getBytes(StandardCharsets.UTF_8)));
		SessionSettings initiatorSettings = new SessionSettings(
				new ByteArrayInputStream(initiatorCfg.getBytes(StandardCharsets.UTF_8)));

		SocketAcceptor acceptor = new SocketAcceptor(new LocalExchangeSimulator(), new MemoryStoreFactory(),
				acceptorSettings, new SLF4JLogFactory(acceptorSettings), new DefaultMessageFactory());

		FixOrderRouter router = new FixOrderRouter();
		SocketInitiator initiator = new SocketInitiator(router, new MemoryStoreFactory(), initiatorSettings,
				new SLF4JLogFactory(initiatorSettings), new DefaultMessageFactory());

		try {
			acceptor.start();
			initiator.start();
			assertTrue(router.awaitLogon(5, TimeUnit.SECONDS), "FIX session failed to logon");

			PreTradeRiskGate riskGate = new PreTradeRiskGate(5_000, 5_000L * 500 * SCALE, 500);
			TwapStrategy twap = new TwapStrategy(riskGate);
			ParentOrder parent = new ParentOrder(101L, "0700.HK", Side.BUY, 1_000, 382 * SCALE, 1_000L, 5_000L, 100);
			twap.onParentOrder(parent);

			List<ExecutionReport> fills = new CopyOnWriteArrayList<>();
			CountDownLatch allFilled = new CountDownLatch(4);

			router.setReportListener(report -> {
				twap.onExecutionReport(report);
				if (report.status() == ExecutionReport.Status.FILLED) {
					fills.add(report);
					allFilled.countDown();
				}
			});

			long arrivalMid = 380 * SCALE;
			long[] timestamps = { 2_000L, 3_000L, 4_000L, 5_000L };
			long[] askPrices = { 380 * SCALE, 380 * SCALE + 2_000L, 380 * SCALE + 4_000L, 380 * SCALE + 6_000L };

			for (int i = 0; i < timestamps.length; i++) {
				MarketTick tick = new MarketTick("0700.HK", askPrices[i] - 2_000L, askPrices[i], askPrices[i], 500,
						timestamps[i]);
				twap.onMarketTick(tick, router);
			}

			assertTrue(allFilled.await(5, TimeUnit.SECONDS), "Timed out waiting for FIX ExecutionReports");
			assertTrue(twap.isComplete());
			assertEquals(1_000, twap.getFilledQty());
			assertEquals(4, fills.size());

			double slippageBps = TcaCalculator.slippageBps(Side.BUY, arrivalMid, fills);
			assertTrue(slippageBps > 0.0 && slippageBps < 20.0);
		} finally {
			initiator.stop();
			acceptor.stop();
		}
	}
}