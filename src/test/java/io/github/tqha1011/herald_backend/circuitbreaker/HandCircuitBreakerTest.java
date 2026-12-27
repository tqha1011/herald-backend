package io.github.tqha1011.herald_backend.circuitbreaker;

import java.time.Clock;

class HandCircuitBreakerTest extends ProviderCircuitBreakerContractTest {

	@Override
	ProviderCircuitBreaker create(CircuitBreakerProperties properties, Clock clock) {
		return new HandCircuitBreaker(properties, clock);
	}
}
