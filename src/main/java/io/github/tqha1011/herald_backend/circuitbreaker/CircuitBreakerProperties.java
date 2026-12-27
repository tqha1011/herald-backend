package io.github.tqha1011.herald_backend.circuitbreaker;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * When a provider is cut off and how it gets back.
 *
 * @param failureRateThreshold share of failed calls, above 0 up to 1, that opens the breaker
 * @param windowSize how many of the latest calls that share is measured over
 * @param minimumCalls calls needed before the share means anything, so one early failure opens nothing
 * @param waitDuration how long it stays open before probing
 * @param halfOpenProbes calls let through while half open
 * @param type which implementation to run
 */
@ConfigurationProperties("herald.circuit-breaker")
public record CircuitBreakerProperties(double failureRateThreshold, int windowSize, int minimumCalls,
		Duration waitDuration, int halfOpenProbes, CircuitBreakerType type) {

	/** Compact constructor: runs when the config is bound, so a bad value stops the startup. */
	public CircuitBreakerProperties {
		if (failureRateThreshold <= 0 || failureRateThreshold > 1) {
			throw new IllegalArgumentException("failure-rate-threshold must be above 0 and at most 1");
		}
		if (minimumCalls < 1 || windowSize < minimumCalls) {
			throw new IllegalArgumentException("need 1 <= minimum-calls <= window-size");
		}
		if (waitDuration == null || !waitDuration.isPositive()) {
			throw new IllegalArgumentException("wait-duration must be positive");
		}
		if (halfOpenProbes < 1) {
			throw new IllegalArgumentException("half-open-probes must be at least 1");
		}
		if (type == null) {
			throw new IllegalArgumentException("type must be hand or resilience4j");
		}
	}
}
