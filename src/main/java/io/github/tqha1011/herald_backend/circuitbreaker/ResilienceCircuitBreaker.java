package io.github.tqha1011.herald_backend.circuitbreaker;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.tqha1011.herald_backend.provider.Outcome;

/** The Resilience4j breaker behind our interface, so the worker cannot tell which one it talks to. */
public class ResilienceCircuitBreaker implements ProviderCircuitBreaker {

	/** The library only counts a failure that comes with an exception. */
	private static final RuntimeException PROVIDER_FAILED = new RuntimeException("provider call failed");

	private final CircuitBreaker delegate;
	private final Duration waitDuration;
	private final Clock clock;
	/** The library keeps the moment it opened to itself, so it is noted here for {@link #state()}. */
	private volatile Instant openedAt;

	private ResilienceCircuitBreaker(CircuitBreaker delegate, Duration waitDuration, Clock clock) {
		this.delegate = delegate;
		this.waitDuration = waitDuration;
		this.clock = clock;
		delegate.getEventPublisher().onStateTransition(event -> {
			if (event.getStateTransition().getToState() == CircuitBreaker.State.OPEN) {
				openedAt = clock.instant();
			}
		});
	}

	static ResilienceCircuitBreaker create(String name, CircuitBreakerProperties properties, Clock clock) {
		return new ResilienceCircuitBreaker(CircuitBreaker.of(name, config(properties, clock)),
				properties.waitDuration(), clock);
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
			// As the hand-written one: HALF_OPEN once the wait is over, though the library moves only when asked.
			case OPEN -> waitIsOver() ? CircuitState.HALF_OPEN : CircuitState.OPEN;
			case FORCED_OPEN -> CircuitState.OPEN;
			case HALF_OPEN -> CircuitState.HALF_OPEN;
			// The other states of the library let every call through.
			default -> CircuitState.CLOSED;
		};
	}

	private boolean waitIsOver() {
		Instant opened = openedAt;
		return opened != null && clock.instant().isAfter(opened.plus(waitDuration));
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
