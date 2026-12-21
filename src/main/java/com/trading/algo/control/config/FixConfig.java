package com.trading.algo.control.config;

import com.trading.algo.core.router.FixOrderRouter;
import com.trading.algo.simulator.LocalExchangeSimulator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import quickfix.*;

import java.io.InputStream;

@Configuration
@ConditionalOnProperty(name = "algo.fix.enabled", havingValue = "true")
public class FixConfig {

	@Bean
	public FixOrderRouter fixOrderRouter() {
		return new FixOrderRouter();
	}

	@Bean(initMethod = "start", destroyMethod = "stop")
	public SocketAcceptor exchangeAcceptor() throws Exception {
		try (InputStream in = new ClassPathResource("fix/acceptor.cfg").getInputStream()) {
			SessionSettings settings = new SessionSettings(in);
			return new SocketAcceptor(new LocalExchangeSimulator(), new MemoryStoreFactory(), settings,
					new SLF4JLogFactory(settings), new DefaultMessageFactory());
		}
	}

	@Bean(initMethod = "start", destroyMethod = "stop")
	public SocketInitiator fixInitiator(FixOrderRouter fixOrderRouter, SocketAcceptor exchangeAcceptor)
			throws Exception {
		try (InputStream in = new ClassPathResource("fix/initiator.cfg").getInputStream()) {
			SessionSettings settings = new SessionSettings(in);
			return new SocketInitiator(fixOrderRouter, new MemoryStoreFactory(), settings,
					new SLF4JLogFactory(settings), new DefaultMessageFactory());
		}
	}
}