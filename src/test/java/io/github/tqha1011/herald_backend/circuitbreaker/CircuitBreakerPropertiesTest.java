package io.github.tqha1011.herald_backend.circuitbreaker;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class CircuitBreakerPropertiesTest {

	private static final Duration WAIT = Duration.ofSeconds(30);

	@Test
	void acceptsASensibleConfig() {
		assertThatCode(() -> new CircuitBreakerProperties(0.5, 20, 10, WAIT, 3, CircuitBreakerType.HAND)).doesNotThrowAnyException();
	}

	@Test
	void refusesValuesThatWouldBreakTheBreaker() {
		// A threshold of 0 opens on success, one above 1 never opens.
		assertRefused(() -> new CircuitBreakerProperties(0, 20, 10, WAIT, 3, CircuitBreakerType.HAND));
		assertRefused(() -> new CircuitBreakerProperties(1.5, 20, 10, WAIT, 3, CircuitBreakerType.HAND));
		assertRefused(() -> new CircuitBreakerProperties(0.5, 0, 0, WAIT, 3, CircuitBreakerType.HAND));
		assertRefused(() -> new CircuitBreakerProperties(0.5, 20, 0, WAIT, 3, CircuitBreakerType.HAND));
		// More calls required than the window holds: it could never open.
		assertRefused(() -> new CircuitBreakerProperties(0.5, 20, 21, WAIT, 3, CircuitBreakerType.HAND));
		assertRefused(() -> new CircuitBreakerProperties(0.5, 20, 10, null, 3, CircuitBreakerType.HAND));
		assertRefused(() -> new CircuitBreakerProperties(0.5, 20, 10, Duration.ZERO, 3, CircuitBreakerType.HAND));
		assertRefused(() -> new CircuitBreakerProperties(0.5, 20, 10, WAIT, 3, null));
		// No probe means no way back to CLOSED.
		assertRefused(() -> new CircuitBreakerProperties(0.5, 20, 10, WAIT, 0, CircuitBreakerType.HAND));
	}

	private static void assertRefused(Runnable construction) {
		assertThatThrownBy(construction::run).isInstanceOf(IllegalArgumentException.class);
	}
}
