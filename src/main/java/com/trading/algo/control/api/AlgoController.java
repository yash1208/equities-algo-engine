package com.trading.algo.control.api;

import com.trading.algo.control.dto.MarketTickDto;
import com.trading.algo.control.dto.ParentOrderDto;
import com.trading.algo.control.dto.TcaResponseDto;
import com.trading.algo.control.service.AlgoEngineService;
import com.trading.algo.core.engine.LatencyRecorder;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1")
public class AlgoController {

	private final AlgoEngineService engineService;

	public AlgoController(AlgoEngineService engineService) {
		this.engineService = engineService;
	}

	@PostMapping("/orders")
	public ResponseEntity submitOrder(@RequestBody ParentOrderDto dto) {
		engineService.submitParentOrder(dto);
		return ResponseEntity.accepted().body(
				Map.of("status", "ACCEPTED", "parentOrderId", dto.parentOrderId(), "strategy", dto.strategyType()));
	}

	@PostMapping("/ticks")
	public ResponseEntity<Void> publishTick(@RequestBody MarketTickDto dto) {
		engineService.onMarketTick(dto);
		return ResponseEntity.ok().build();
	}

	@PostMapping("/risk/kill-switch")
	public ResponseEntity toggleKillSwitch(@RequestParam boolean active) {
		engineService.setKillSwitch(active);
		return ResponseEntity.ok(Map.of("killSwitchActive", active));
	}

	@GetMapping("/tca/{parentOrderId}")
	public ResponseEntity<TcaResponseDto> getTca(@PathVariable long parentOrderId) {
		return ResponseEntity.ok(engineService.getTca(parentOrderId));
	}
	
	@GetMapping("/metrics/latency")
	public ResponseEntity<LatencyRecorder.Snapshot> getLatencyMetrics() {
	    return ResponseEntity.ok(engineService.getLatencySnapshot());
	}
}