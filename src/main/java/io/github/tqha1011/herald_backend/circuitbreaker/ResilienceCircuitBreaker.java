package io.github.tqha1011.herald_backend.circuitbreaker;

import java.time.Clock;
import java.util.concurrent.TimeUnit;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.tqha1011.herald_backend.provider.Outcome;
import lombok.RequiredArgsConstructor;

/** The Resilience4j breaker behind our interface, so the worker cannot tell which one it talks to. */
@RequiredArgsConstructor
public class ResilienceCircuitBreaker implements ProviderCircuitBreaker {

	/** The library only counts a failure that comes with an exception. */
	private static final RuntimeException PROVIDER_FAILED = new RuntimeException("provider call failed");

	private final CircuitBreaker delegate;

	static ResilienceCircuitBreaker create(String name, CircuitBreakerProperties properties, Clock clock) {
		return new ResilienceCircuitBreaker(CircuitBreaker.of(name, config(properties, clock)));
	}

	private static CircuitBreakerConfig config(CircuitBreakerProperties properties, Clock clock) {
		return CircuitBreakerConfig.custom()
				// Ours is a share up to 1, the library's a percentage.
				.failureRateThreshold((float) (properties.failureRateThreshold() * 100))
				.slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
				.slidingWindowSize(properties.windowSize())
				.minimumNumberOfCalls(properties.minimumCalls())
				.waitDurationInOpenState(properties.waitDuration())
				.permittedNumberOfCallsInHalfOpenState(properties.halfOpenProbes())
				.clock(clock)
				.build();
	}

	@Override
	public CircuitState state() {
		return switch (delegate.getState()) {
			case OPEN, FORCED_OPEN -> CircuitState.OPEN;
			case HALF_OPEN -> CircuitState.HALF_OPEN;
			// The other states of the library let every call through.
			default -> CircuitState.CLOSED;
		};
	}

	@Override
	public boolean tryAcquirePermit() {
		return delegate.tryAcquirePermission();
	}

	@Override
	public void record(Outcome outcome) {
		switch (outcome.status()) {
			case OK -> delegate.onSuccess(outcome.latencyMs(), TimeUnit.MILLISECONDS);
			case ERROR, TIMEOUT -> delegate.onError(outcome.latencyMs(), TimeUnit.MILLISECONDS, PROVIDER_FAILED);
			// Says nothing about the provider's health, so only the permit goes back.
			case REJECTED, RATE_LIMITED -> delegate.releasePermission();
		}
	}
}
