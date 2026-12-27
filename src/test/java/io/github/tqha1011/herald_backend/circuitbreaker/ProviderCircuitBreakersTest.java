package io.github.tqha1011.herald_backend.circuitbreaker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;

import io.github.tqha1011.herald_backend.notification.AttemptOutcome;
import io.github.tqha1011.herald_backend.provider.Outcome;

class ProviderCircuitBreakersTest {

	// One failure is enough to open, which keeps the tests about who shares a breaker.
	private final ProviderCircuitBreakers breakers = new ProviderCircuitBreakers(
			properties(CircuitBreakerType.HAND), Clock.systemUTC());

	@Test
	void aChannelRemembersItsFailures() {
		fail(1L);

		assertThat(breakers.forChannel(1L).tryAcquirePermit()).isFalse();
	}

	@Test
	void oneChannelOpeningLeavesTheOthersClosed() {
		fail(1L);

		assertThat(breakers.forChannel(2L).tryAcquirePermit()).isTrue();
	}

	@Test
	void concurrentFirstCallersShareOneBreaker() throws InterruptedException {
		var start = new CountDownLatch(1);
		var seen = ConcurrentHashMap.<ProviderCircuitBreaker>newKeySet();

		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			for (int i = 0; i < 200; i++) {
				executor.submit(() -> {
					start.await();
					seen.add(breakers.forChannel(1L));
					return null;
				});
			}
			start.countDown();
		}

		assertThat(seen).hasSize(1);
	}

	@Test
	void theConfiguredTypePicksTheImplementation() {
		assertThat(breakers.forChannel(1L)).isInstanceOf(HandCircuitBreaker.class);

		var library = new ProviderCircuitBreakers(properties(CircuitBreakerType.RESILIENCE4J), Clock.systemUTC());

		assertThat(library.forChannel(1L)).isInstanceOf(ResilienceCircuitBreaker.class);
	}

	private static CircuitBreakerProperties properties(CircuitBreakerType type) {
		return new CircuitBreakerProperties(0.5, 1, 1, Duration.ofSeconds(30), 1, type);
	}

	private void fail(long providerChannelId) {
		breakers.forChannel(providerChannelId).record(new Outcome(AttemptOutcome.ERROR, 1, null, null));
	}
}
