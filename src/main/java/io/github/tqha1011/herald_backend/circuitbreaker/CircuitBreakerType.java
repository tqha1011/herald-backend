package io.github.tqha1011.herald_backend.circuitbreaker;

/** Which {@link ProviderCircuitBreaker} runs: the hand-written one or the library's. Never both. */
public enum CircuitBreakerType {
	HAND, RESILIENCE4J
}
