package io.github.tqha1011.herald_backend.circuitbreaker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;

import org.junit.jupiter.api.Test;

import io.github.tqha1011.herald_backend.notification.AttemptOutcome;

class HandCircuitBreakerTest extends ProviderCircuitBreakerContractTest {

	@Override
	ProviderCircuitBreaker create(CircuitBreakerProperties properties, Clock clock) {
		return new HandCircuitBreaker(properties, clock);
	}

	@Test
	void oneFailedProbeOpensAgainAndRestartsTheWait() {
		openAndWait();
		assertThat(breaker.tryAcquirePermit()).isTrue();

		record(AttemptOutcome.TIMEOUT, 1);

		clock.advance(WAIT.minusMillis(1));
		assertThat(breaker.tryAcquirePermit()).isFalse();
		clock.advance(PAST_THE_EDGE);
		assertThat(breaker.tryAcquirePermit()).isTrue();
	}

	@Test
	void theNextHalfOpenCountsSuccessesFromZero() {
		openAndWait();
		takeAllProbes();
		record(AttemptOutcome.OK, PROBES - 1);
		record(AttemptOutcome.ERROR, 1);

		clock.advance(WAIT.plusMillis(1));
		takeAllProbes();
		record(AttemptOutcome.OK, 1);

		assertThat(breaker.tryAcquirePermit()).isFalse();
	}
}
