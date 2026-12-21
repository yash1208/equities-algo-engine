package com.trading.algo.core.router;

import com.trading.algo.core.model.ChildOrderRequest;
import com.trading.algo.core.model.ExecutionReport;
import com.trading.algo.core.model.MarketTick;
import com.trading.algo.core.model.Side;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import quickfix.*;
import quickfix.field.*;
import quickfix.fix44.NewOrderSingle;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class FixOrderRouter implements OrderRouter, OrderReconciler, Application {

	private static final Logger log = LoggerFactory.getLogger(FixOrderRouter.class);

	private final Map<String, Long> clOrdIdToParentId = new ConcurrentHashMap<>();
	private final CountDownLatch logonLatch = new CountDownLatch(1);

	private volatile SessionID activeSessionId;
	private volatile ExecutionReportListener reportListener;
	
	private volatile SessionStateListener sessionStateListener;

    public void setSessionStateListener(SessionStateListener listener) {
        this.sessionStateListener = listener;
    }

	public void setReportListener(ExecutionReportListener reportListener) {
		this.reportListener = reportListener;
	}

	public boolean awaitLogon(long timeout, TimeUnit unit) throws InterruptedException {
		return logonLatch.await(timeout, unit);
	}

	public boolean isLoggedOn() {
		return activeSessionId != null && Session.lookupSession(activeSessionId) != null
				&& Session.lookupSession(activeSessionId).isLoggedOn();
	}

	@Override
	public void sendChildOrder(ChildOrderRequest req) {
		SessionID sessionId = this.activeSessionId;
		if (sessionId == null) {
			throw new IllegalStateException(
					"FIX session not logged on; cannot route childOrderId=" + req.childOrderId());
		}

		String clOrdId = String.valueOf(req.childOrderId());
		clOrdIdToParentId.put(clOrdId, req.parentOrderId());

		char fixSide = (req.side() == Side.BUY) ? quickfix.field.Side.BUY : quickfix.field.Side.SELL;
		double unscaledPrice = (double) req.limitPrice() / MarketTick.PRICE_SCALE;

		NewOrderSingle nos = new NewOrderSingle(new ClOrdID(clOrdId), new quickfix.field.Side(fixSide),
				new TransactTime(), new OrdType(OrdType.LIMIT));
		nos.set(new Symbol(req.symbol()));
		nos.set(new OrderQty(req.qty()));
		nos.set(new Price(unscaledPrice));
		nos.set(new TimeInForce(TimeInForce.DAY));
		nos.set(new HandlInst('1')); // Automated execution, no broker intervention

		try {
			Session.sendToTarget(nos, sessionId);
		} catch (SessionNotFound e) {
			clOrdIdToParentId.remove(clOrdId);
			throw new IllegalStateException("Failed to send FIX NewOrderSingle for clOrdId=" + clOrdId, e);
		}
	}

	// ==================== QuickFIX/J Application Callbacks ====================

	@Override
	public void onCreate(SessionID sessionId) {
		log.info("FIX Initiator session created: {}", sessionId);
	}

	@Override
	public void onLogon(SessionID sessionId) {
		this.activeSessionId = sessionId;
        logonLatch.countDown();
        log.info("FIX Initiator logged on: {}", sessionId);
        SessionStateListener listener = this.sessionStateListener;
        if (listener != null) {
            listener.onSessionReconnected();
        }
	}

	@Override
	public void onLogout(SessionID sessionId) {
		this.activeSessionId = null;
		log.warn("FIX Initiator logged out: {}", sessionId);
		SessionStateListener listener = this.sessionStateListener;
        if (listener != null) {
            listener.onSessionDisconnected();
        }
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
		if (message instanceof quickfix.fix44.ExecutionReport fixReport) {
			handleExecutionReport(fixReport);
		}
	}

	private void handleExecutionReport(quickfix.fix44.ExecutionReport fixReport) throws FieldNotFound {
		String clOrdId = fixReport.getClOrdID().getValue();
		Long parentOrderId = clOrdIdToParentId.get(clOrdId);
		if (parentOrderId == null) {
			log.warn("Ignoring ExecutionReport for unknown clOrdId={}", clOrdId);
			return;
		}

		char execType = fixReport.getExecType().getValue();
		char ordStatus = fixReport.getOrdStatus().getValue();
		ExecutionReport.Status status = mapStatus(execType, ordStatus);

		long lastQty = fixReport.isSetLastQty() ? Math.round(fixReport.getLastQty().getValue()) : 0L;
		long lastPxScaled = fixReport.isSetLastPx()
				? Math.round(fixReport.getLastPx().getValue() * MarketTick.PRICE_SCALE)
				: 0L;

		if (status == ExecutionReport.Status.FILLED || status == ExecutionReport.Status.CANCELED
				|| status == ExecutionReport.Status.REJECTED) {
			clOrdIdToParentId.remove(clOrdId);
		}

		ExecutionReport domainReport = new ExecutionReport(Long.parseLong(clOrdId), parentOrderId, lastQty,
				lastPxScaled, status, System.currentTimeMillis());

		ExecutionReportListener listener = this.reportListener;
		if (listener != null) {
			listener.onExecutionReport(domainReport);
		}
	}

	private static ExecutionReport.Status mapStatus(char execType, char ordStatus) {
		if (execType == ExecType.REJECTED || ordStatus == OrdStatus.REJECTED) {
			return ExecutionReport.Status.REJECTED;
		}
		if (execType == ExecType.CANCELED || ordStatus == OrdStatus.CANCELED) {
			return ExecutionReport.Status.CANCELED;
		}
		if (ordStatus == OrdStatus.FILLED) {
			return ExecutionReport.Status.FILLED;
		}
		if (ordStatus == OrdStatus.PARTIALLY_FILLED) {
			return ExecutionReport.Status.PARTIAL_FILL;
		}
		return ExecutionReport.Status.NEW;
	}

	@Override
    public void requestOrderStatus(ChildOrderRequest openChild) {
        SessionID sessionId = this.activeSessionId;
        if (sessionId == null) {
            return;
        }
        String clOrdId = String.valueOf(openChild.childOrderId());
        clOrdIdToParentId.putIfAbsent(clOrdId, openChild.parentOrderId());

        char fixSide = (openChild.side() == Side.BUY)
                ? quickfix.field.Side.BUY
                : quickfix.field.Side.SELL;

        quickfix.fix44.OrderStatusRequest statusReq = new quickfix.fix44.OrderStatusRequest();
        statusReq.set(new ClOrdID(clOrdId));
        statusReq.set(new Symbol(openChild.symbol()));
        statusReq.set(new quickfix.field.Side(fixSide));

        try {
            Session.sendToTarget(statusReq, sessionId);
        } catch (SessionNotFound e) {
            log.error("Failed to send FIX OrderStatusRequest (35=H) for clOrdId={}", clOrdId, e);
        }
    }
}