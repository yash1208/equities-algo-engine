package com.trading.algo.simulator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import quickfix.*;
import quickfix.field.*;
import quickfix.fix44.ExecutionReport;
import quickfix.fix44.NewOrderSingle;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public final class LocalExchangeSimulator implements Application {

	private static final Logger log = LoggerFactory.getLogger(LocalExchangeSimulator.class);

	private final AtomicLong orderIdSeq = new AtomicLong(500_000);
	private final AtomicLong execIdSeq = new AtomicLong(900_000);
	
	private record StoredOrder(String exchOrderId, String clOrdId, String symbol, char side, double qty, double price) {}
	private final Map<String, StoredOrder> orderStore = new ConcurrentHashMap<>();

	@Override
	public void onCreate(SessionID sessionId) {
		log.info("Exchange Simulator session created: {}", sessionId);
	}

	@Override
	public void onLogon(SessionID sessionId) {
		log.info("Exchange Simulator client logged on: {}", sessionId);
	}

	@Override
	public void onLogout(SessionID sessionId) {
		log.info("Exchange Simulator client logged out: {}", sessionId);
	}

	@Override
	public void toAdmin(Message message, SessionID sessionId) {
	}

	@Override
	public void fromAdmin(Message message, SessionID sessionId) {
	}

	@Override
	public void toApp(Message message, SessionID sessionId) {
	}

	@Override
	public void fromApp(Message message, SessionID sessionId) throws FieldNotFound {
		if (message instanceof NewOrderSingle nos) {
			processNewOrder(nos, sessionId);
		} else if (message instanceof quickfix.fix44.OrderStatusRequest osr) {
	        processOrderStatusRequest(osr, sessionId);
	    }
	}

	private void processNewOrder(NewOrderSingle nos, SessionID sessionId) throws FieldNotFound {
		String clOrdId = nos.getClOrdID().getValue();
		String symbol = nos.getSymbol().getValue();
		char side = nos.getSide().getValue();
		double qty = nos.getOrderQty().getValue();
		double price = nos.getPrice().getValue();
		String exchOrderId = "EX-" + orderIdSeq.getAndIncrement();

		try {
			if (qty <= 0 || price <= 0) {
				ExecutionReport reject = new ExecutionReport(new OrderID(exchOrderId),
						new ExecID("E-" + execIdSeq.getAndIncrement()), new ExecType(ExecType.REJECTED),
						new OrdStatus(OrdStatus.REJECTED), new Side(side), new LeavesQty(0), new CumQty(0),
						new AvgPx(0));
				reject.set(new ClOrdID(clOrdId));
				reject.set(new Symbol(symbol));
				reject.set(new OrderQty(qty));
				reject.set(new Text("Invalid quantity or price"));
				Session.sendToTarget(reject, sessionId);
				return;
			}

			// 1. Send NEW acknowledgement (150=0, 39=0)
			ExecutionReport ack = new ExecutionReport(new OrderID(exchOrderId),
					new ExecID("E-" + execIdSeq.getAndIncrement()), new ExecType(ExecType.NEW),
					new OrdStatus(OrdStatus.NEW), new Side(side), new LeavesQty(qty), new CumQty(0), new AvgPx(0));
			ack.set(new ClOrdID(clOrdId));
			ack.set(new Symbol(symbol));
			ack.set(new OrderQty(qty));
			Session.sendToTarget(ack, sessionId);

			// 2. Send FILLED execution report (150=F, 39=2)
			ExecutionReport fill = new ExecutionReport(new OrderID(exchOrderId),
					new ExecID("E-" + execIdSeq.getAndIncrement()), new ExecType(ExecType.TRADE),
					new OrdStatus(OrdStatus.FILLED), new Side(side), new LeavesQty(0), new CumQty(qty),
					new AvgPx(price));
			fill.set(new ClOrdID(clOrdId));
			fill.set(new Symbol(symbol));
			fill.set(new OrderQty(qty));
			fill.set(new LastQty(qty));
			fill.set(new LastPx(price));
			
			orderStore.put(clOrdId, new StoredOrder(exchOrderId, clOrdId, symbol, side, qty, price));
			
			Session.sendToTarget(fill, sessionId);

		} catch (SessionNotFound e) {
			log.error("Session lost while sending ExecutionReport for clOrdId={}", clOrdId, e);
		}
	}
	
	private void processOrderStatusRequest(quickfix.fix44.OrderStatusRequest osr, SessionID sessionId) throws FieldNotFound {
	    String clOrdId = osr.getClOrdID().getValue();
	    StoredOrder stored = orderStore.get(clOrdId);
	    if (stored == null) {
	        return;
	    }
	    try {
	        ExecutionReport statusReport = new ExecutionReport(
	                new OrderID(stored.exchOrderId()),
	                new ExecID("R-" + execIdSeq.getAndIncrement()),
	                new ExecType(ExecType.ORDER_STATUS),
	                new OrdStatus(OrdStatus.FILLED),
	                new Side(stored.side()),
	                new LeavesQty(0),
	                new CumQty(stored.qty()),
	                new AvgPx(stored.price())
	        );
	        statusReport.set(new ClOrdID(stored.clOrdId()));
	        statusReport.set(new Symbol(stored.symbol()));
	        statusReport.set(new OrderQty(stored.qty()));
	        statusReport.set(new LastQty(stored.qty()));
	        statusReport.set(new LastPx(stored.price()));
	        Session.sendToTarget(statusReport, sessionId);
	    } catch (SessionNotFound e) {
	        log.error("Session lost while answering OrderStatusRequest for clOrdId={}", clOrdId, e);
	    }
	}
}