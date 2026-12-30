package io.github.tqha1011.herald_backend.circuitbreaker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import io.github.tqha1011.herald_backend.MutableClock;
import io.github.tqha1011.herald_backend.notification.AttemptOutcome;
import io.github.tqha1011.herald_backend.provider.Outcome;

/**
 * How every {@link ProviderCircuitBreaker} must behave. One subclass per implementation, which also holds
 * what only that implementation does: they differ on a failed probe.
 */
abstract class ProviderCircuitBreakerContractTest {

	static final Duration WAIT = Duration.ofSeconds(30);
	static final int PROBES = 3;
	/** Takes {@code WAIT - 1ms} to just past the wait: the library does not probe at the exact instant. */
	static final Duration PAST_THE_EDGE = Duration.ofMillis(2);

	final MutableClock clock = new MutableClock();

	// minimum-calls equals the window, so the breaker can only open if the window really holds that many.
	final ProviderCircuitBreaker breaker =
			create(new CircuitBreakerProperties(0.5, 4, 4, WAIT, PROBES, CircuitBreakerType.HAND), clock);

	abstract ProviderCircuitBreaker create(CircuitBreakerProperties properties, Clock clock);

	@Test
	void staysClosedUntilEnoughCallsWereSeen() {
		record(AttemptOutcome.ERROR, 3);

		assertThat(breaker.tryAcquirePermit()).isTrue();
	}

	@Test
	void opensWhenTheFailureShareReachesTheThreshold() {
		record(AttemptOutcome.OK, 2);
		record(AttemptOutcome.ERROR, 1);
		record(AttemptOutcome.TIMEOUT, 1);

		assertThat(breaker.tryAcquirePermit()).isFalse();
	}

	@Test
	void staysClosedBelowTheThreshold() {
		record(AttemptOutcome.OK, 3);
		record(AttemptOutcome.ERROR, 1);

		assertThat(breaker.tryAcquirePermit()).isTrue();
	}

	@Test
	void onlyTheLatestCallsCount() {
		record(AttemptOutcome.ERROR, 1);
		record(AttemptOutcome.OK, 4);
		// The first failure has left the window: one in four.
		record(AttemptOutcome.ERROR, 1);
		assertThat(breaker.tryAcquirePermit()).isTrue();

		record(AttemptOutcome.ERROR, 1);
		assertThat(breaker.tryAcquirePermit()).isFalse();
	}

	@Test
	void rejectedAndRateLimitedSayNothingAboutTheProvider() {
		record(AttemptOutcome.ERROR, 3);
		record(AttemptOutcome.REJECTED, 10);
		record(AttemptOutcome.RATE_LIMITED, 10);

		assertThat(breaker.tryAcquirePermit()).isTrue();
	}

	@Test
	void staysOpenUntilTheWaitHasPassed() {
		open();

		clock.advance(WAIT.minusMillis(1));
		assertThat(breaker.tryAcquirePermit()).isFalse();

		clock.advance(PAST_THE_EDGE);
		assertThat(breaker.tryAcquirePermit()).isTrue();
	}

	@Test
	void resultsArrivingWhileOpenAreIgnored() {
		open();

		record(AttemptOutcome.OK, 10);

		assertThat(breaker.tryAcquirePermit()).isFalse();
	}

	@Test
	void halfOpenLetsOnlyTheProbesThrough() {
		openAndWait();

		takeAllProbes();

		assertThat(breaker.tryAcquirePermit()).isFalse();
	}

	@Test
	void closesOnlyWhenEveryProbeSucceeded() {
		openAndWait();
		takeAllProbes();

		record(AttemptOutcome.OK, PROBES - 1);
		assertThat(breaker.tryAcquirePermit()).isFalse();

		record(AttemptOutcome.OK, 1);
		for (int i = 0; i < 10; i++) {
			assertThat(breaker.tryAcquirePermit()).isTrue();
		}
	}

	@Test
	void closingForgetsTheOldFailures() {
		openAndWait();
		takeAllProbes();
		record(AttemptOutcome.OK, PROBES);

		record(AttemptOutcome.ERROR, 3);

		assertThat(breaker.tryAcquirePermit()).isTrue();
	}

	@Test
	void aProbeThatProvesNothingGivesItsPermitBack() {
		openAndWait();
		takeAllProbes();

		record(AttemptOutcome.REJECTED, 1);
		assertThat(breaker.tryAcquirePermit()).isTrue();

		record(AttemptOutcome.RATE_LIMITED, 1);
		assertThat(breaker.tryAcquirePermit()).isTrue();
	}

	@Test
	void concurrentCallersCannotTakeMoreThanTheProbes() throws InterruptedException {
		openAndWait();
		var start = new CountDownLatch(1);
		var granted = new AtomicInteger();

		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			for (int i = 0; i < 200; i++) {
				executor.submit(() -> {
					start.await();
					if (breaker.tryAcquirePermit()) {
						granted.incrementAndGet();
					}
					return null;
				});
			}
			start.countDown();
		}

		assertThat(granted.get()).isEqualTo(PROBES);
	}

	@Test
	void stateFollowsTheBreaker() {
		assertThat(breaker.state()).isEqualTo(CircuitState.CLOSED);

		open();
		assertThat(breaker.state()).isEqualTo(CircuitState.OPEN);

		clock.advance(WAIT.plusMillis(1));
		takeAllProbes();
		assertThat(breaker.state()).isEqualTo(CircuitState.HALF_OPEN);

		record(AttemptOutcome.OK, PROBES);
		assertThat(breaker.state()).isEqualTo(CircuitState.CLOSED);
	}

/** The standby is only asked while the primary refuses, so its state must not wait for a caller. */
	@Test
	void stateShowsHalfOpenOnceTheWaitHasPassedEvenIfNobodyAsks() {
		open();

		clock.advance(WAIT.minusMillis(1));
		assertThat(breaker.state()).isEqualTo(CircuitState.OPEN);

		clock.advance(PAST_THE_EDGE);
		assertThat(breaker.state()).isEqualTo(CircuitState.HALF_OPEN);

		// Reading the state hands out nothing: every probe is still there.
		takeAllProbes();
		assertThat(breaker.tryAcquirePermit()).isFalse();

		// A new OPEN starts a new wait.
		record(AttemptOutcome.ERROR, PROBES);
		assertThat(breaker.state()).isEqualTo(CircuitState.OPEN);
	}

		void record(AttemptOutcome status, int times) {
		for (int i = 0; i < times; i++) {
			breaker.record(new Outcome(status, 1, null, null));
		}
	}

	void open() {
		record(AttemptOutcome.ERROR, 4);
	}

	void openAndWait() {
		open();
		clock.advance(WAIT.plusMillis(1));
	}

	void takeAllProbes() {
		for (int i = 0; i < PROBES; i++) {
			assertThat(breaker.tryAcquirePermit()).isTrue();
		}
	}
}
