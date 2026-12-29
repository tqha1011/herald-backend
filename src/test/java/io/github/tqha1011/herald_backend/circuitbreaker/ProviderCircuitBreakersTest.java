package io.github.tqha1011.herald_backend.circuitbreaker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.Test;

import io.github.tqha1011.herald_backend.metrics.HeraldMetrics;
import io.github.tqha1011.herald_backend.notification.AttemptOutcome;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.provider.Outcome;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

class ProviderCircuitBreakersTest {

	// One failure is enough to open, which keeps the tests about who shares a breaker.
	private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
	private final ProviderCircuitBreakers breakers = breakersOf(CircuitBreakerType.HAND);

	@Test
	void aChannelRemembersItsFailures() {
		fail(1L);

		assertThat(breakers.forChannel(1L, "primary", Channel.SMS).tryAcquirePermit()).isFalse();
	}

	@Test
	void oneChannelOpeningLeavesTheOthersClosed() {
		fail(1L);

		assertThat(breakers.forChannel(2L, "primary", Channel.EMAIL).tryAcquirePermit()).isTrue();
	}

	@Test
	void concurrentFirstCallersShareOneBreaker() throws InterruptedException {
		var start = new CountDownLatch(1);
		var seen = ConcurrentHashMap.<ProviderCircuitBreaker>newKeySet();

		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			for (int i = 0; i < 200; i++) {
				executor.submit(() -> {
					start.await();
					seen.add(breakers.forChannel(1L, "primary", Channel.SMS));
					return null;
				});
			}
			start.countDown();
		}

		assertThat(seen).hasSize(1);
	}

	@Test
	void theConfiguredTypePicksTheImplementation() {
		assertThat(breakers.forChannel(1L, "primary", Channel.SMS)).isInstanceOf(HandCircuitBreaker.class);

		var library = breakersOf(CircuitBreakerType.RESILIENCE4J);

		assertThat(library.forChannel(1L, "primary", Channel.SMS)).isInstanceOf(ResilienceCircuitBreaker.class);
	}

	@Test
	void eachBreakerHasAGaugeOfItsState() {
		breakers.forChannel(1L, "primary", Channel.SMS);
		assertThat(stateGauge()).isZero();

		fail(1L);

		assertThat(stateGauge()).isEqualTo(2);
	}

	private double stateGauge() {
		return registry.get("herald.provider.circuit.state")
				.tags("provider", "primary", "channel", "SMS").gauge().value();
	}

	private ProviderCircuitBreakers breakersOf(CircuitBreakerType type) {
		return new ProviderCircuitBreakers(properties(type), Clock.systemUTC(), new HeraldMetrics(registry));
	}

	private static CircuitBreakerProperties properties(CircuitBreakerType type) {
		return new CircuitBreakerProperties(0.5, 1, 1, Duration.ofSeconds(30), 1, type);
	}

	private void fail(long providerChannelId) {
		breakers.forChannel(providerChannelId, "primary", Channel.SMS).record(new Outcome(AttemptOutcome.ERROR, 1, null, null));
	}
}
