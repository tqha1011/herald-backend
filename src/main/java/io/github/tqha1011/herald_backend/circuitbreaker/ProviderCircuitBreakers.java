package io.github.tqha1011.herald_backend.circuitbreaker;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;

/**
 * One breaker per {@code provider_channels} row, kept for the life of the instance: a vendor's SMS can be
 * down while its email works. State is in memory, so each instance finds out on its own.
 */
@Component
@RequiredArgsConstructor
public class ProviderCircuitBreakers {

	private final CircuitBreakerProperties properties;
	private final Clock clock;
	private final Map<Long, ProviderCircuitBreaker> breakers = new ConcurrentHashMap<>();

	public ProviderCircuitBreaker forChannel(long providerChannelId) {
		return breakers.computeIfAbsent(providerChannelId, this::create);
	}

	private ProviderCircuitBreaker create(long providerChannelId) {
		return switch (properties.type()) {
			case HAND -> new HandCircuitBreaker(properties, clock);
			case RESILIENCE4J ->
					ResilienceCircuitBreaker.create("channel-" + providerChannelId, properties, clock);
		};
	}
}
