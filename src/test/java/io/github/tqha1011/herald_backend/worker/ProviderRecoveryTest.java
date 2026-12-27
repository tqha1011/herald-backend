package io.github.tqha1011.herald_backend.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;

import io.github.tqha1011.herald_backend.MutableClock;
import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.circuitbreaker.CircuitBreakerProperties;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Notification;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;
import io.github.tqha1011.herald_backend.notification.NotificationRepository;
import io.github.tqha1011.herald_backend.notification.NotificationStatus;
import io.github.tqha1011.herald_backend.notification.Priority;
import io.github.tqha1011.herald_backend.outbox.OutboxEntry;
import io.github.tqha1011.herald_backend.outbox.OutboxRelay;
import io.github.tqha1011.herald_backend.outbox.OutboxRepository;
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient;
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient.Config;
import io.github.tqha1011.herald_backend.queue.StreamName;

/**
 * Spec 02 §8: primary down, failover, then recovery through half-open. The breakers are the real ones;
 * only their clock is the test's. One subclass per implementation.
 */
@Import({ TestcontainersConfiguration.class, ProviderRecoveryTest.TestClock.class })
@SpringBootTest
abstract class ProviderRecoveryTest {

	@TestConfiguration
	static class TestClock {

		@Bean
		@Primary
		MutableClock mutableClock() {
			return new MutableClock();
		}
	}

	@Autowired
	MutableClock clock;

	@Autowired
	CircuitBreakerProperties breaker;

	@Autowired
	NotificationWorker worker;

	@Autowired
	OutboxRelay relay;

	@Autowired
	SimProviderClient sim;

	@Autowired
	NotificationRepository notifications;

	@Autowired
	OutboxRepository outbox;

	@AfterEach
	void resetProvider() {
		sim.configure(null);
	}

	@Test
	void primaryDownFailsOverAndComesBackThroughHalfOpen() {
		Duration pastTheWait = breaker.waitDuration().plusMillis(1);
		sim.configure(new Config(0, 0, 0, 1000, true));
		primaryFails(true);

		for (int i = 0; i < breaker.minimumCalls(); i++) {
			Notification failed = send();
			assertThat(failed.getLastProvider()).isEqualTo("primary");
			assertThat(failed.getStatus()).isEqualTo(NotificationStatus.RETRY_WAIT);
		}
		assertSentBy("secondary");

		// Still down when the wait ends: a probe reaches it, fails, and it is cut off again.
		clock.advance(pastTheWait);
		assertThat(send().getLastProvider()).isEqualTo("primary");
		// The two implementations differ here: ours reopens at once, the library spends every probe first.
		for (int i = 1; i < breaker.halfOpenProbes(); i++) {
			send();
		}
		assertSentBy("secondary");

		// Repaired, but nobody has asked it yet, so it gets nothing until the wait is over.
		primaryFails(false);
		clock.advance(breaker.waitDuration().minusSeconds(1));
		assertSentBy("secondary");

		// The probes succeed and the breaker closes: more calls than there are probes go to primary.
		clock.advance(Duration.ofSeconds(1).plusMillis(1));
		for (int i = 0; i < breaker.halfOpenProbes() + 2; i++) {
			assertSentBy("primary");
		}
	}

	private void primaryFails(boolean down) {
		sim.configure("primary", Channel.SMS, new Config(0, down ? 1 : 0, 0, 1000, true));
	}

	private void assertSentBy(String provider) {
		Notification n = send();
		assertThat(n.getStatus()).isEqualTo(NotificationStatus.SENT);
		assertThat(n.getLastProvider()).isEqualTo(provider);
	}

	/** One notification through the relay and the worker, and how it ended up. */
	private Notification send() {
		Notification n = notifications.saveAndFlush(Notification.builder()
				.clientId("recovery-test")
				.idempotencyKey(UUID.randomUUID().toString())
				.requestHash(new byte[32])
				.channel(Channel.SMS)
				.priority(Priority.TXN)
				.recipient("+84901234567")
				.payload(new NotificationPayload("hello", null))
				.build());
		outbox.saveAndFlush(
				OutboxEntry.builder().notificationId(n.getId()).stream(StreamName.TXN.key()).build());
		relay.publishBatch(StreamName.TXN.key());
		worker.processBatch(StreamName.TXN);
		assertThat(worker.awaitIdle(Duration.ofSeconds(10), StreamName.TXN)).isTrue();
		return notifications.findById(n.getId()).orElseThrow();
	}
}
