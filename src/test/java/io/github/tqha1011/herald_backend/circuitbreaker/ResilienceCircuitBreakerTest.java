package io.github.tqha1011.herald_backend.circuitbreaker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;

import org.junit.jupiter.api.Test;

import io.github.tqha1011.herald_backend.notification.AttemptOutcome;

class ResilienceCircuitBreakerTest extends ProviderCircuitBreakerContractTest {

	@Override
	ProviderCircuitBreaker create(CircuitBreakerProperties properties, Clock clock) {
		return ResilienceCircuitBreaker.create("test", properties, clock);
	}

	/** Unlike the hand-written one, it waits for every probe and then judges their failure share. */
	@Test
	void oneFailedProbeInThreeStillCloses() {
		openAndWait();
		takeAllProbes();

		record(AttemptOutcome.ERROR, 1);
		record(AttemptOutcome.OK, PROBES - 1);

		for (int i = 0; i < 10; i++) {
			assertThat(breaker.tryAcquirePermit()).isTrue();
		}
	}
}
