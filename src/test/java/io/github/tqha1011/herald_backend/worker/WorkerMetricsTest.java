package io.github.tqha1011.herald_backend.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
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
import io.github.tqha1011.herald_backend.ratelimit.RateLimitService;
import io.micrometer.core.instrument.MeterRegistry;

/** What the worker counts. Counters live as long as the context, so every assertion is a difference. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = { "herald.circuit-breaker.minimum-calls=1000",
		"herald.circuit-breaker.window-size=1000" })
class WorkerMetricsTest {

	@Autowired
	NotificationWorker worker;

	@Autowired
	OutboxRelay relay;

	@Autowired
	NotificationRepository notifications;

	@Autowired
	OutboxRepository outbox;

	@Autowired
	MeterRegistry registry;

	@Autowired
	JdbcTemplate jdbc;

	@MockitoSpyBean
	SimProviderClient sim;

	@MockitoSpyBean
	RateLimitService rateLimit;

	@BeforeEach
	void healthyProvider() {
		sim.configure(new Config(0, 0, 0, 1000, false));
	}

	@AfterEach
	void resetProvider() {
		sim.configure(null);
	}

	@Test
	void sentCountsOneAttemptAndOneLatency() {
		double ok = attempts("OK");
		long sent = latencies();

		deliver(enqueue(null, 0, 0));

		assertThat(attempts("OK")).isEqualTo(ok + 1);
		assertThat(latencies()).isEqualTo(sent + 1);
	}

	@Test
	void aReplayedNotificationIsLeftOutOfTheLatency() {
		double ok = attempts("OK");
		long sent = latencies();

		deliver(enqueue(null, 1, 1));

		assertThat(attempts("OK")).isEqualTo(ok + 1);
		assertThat(latencies()).isEqualTo(sent);
	}

	@Test
	void aFailureWithBudgetLeftIsARetry() {
		sim.configure(new Config(0, 1, 0, 1000, false));
		double errors = attempts("ERROR");
		double retries = retries();
		double dead = dead("retries_exhausted");

		deliver(enqueue(null, 0, 0));

		assertThat(attempts("ERROR")).isEqualTo(errors + 1);
		assertThat(retries()).isEqualTo(retries + 1);
		assertThat(dead("retries_exhausted")).isEqualTo(dead);
	}

	@Test
	void theLastFailureIsDeadNotARetry() {
		sim.configure(new Config(0, 1, 0, 1000, false));
		double retries = retries();
		double dead = dead("retries_exhausted");

		deliver(enqueue(null, 2, 0)); // TXN allows 3 attempts

		assertThat(retries()).isEqualTo(retries);
		assertThat(dead("retries_exhausted")).isEqualTo(dead + 1);
	}

	@Test
	void anExpiredOneIsCountedWithoutAnAttempt() {
		double expired = count("herald.expired", "priority", "TXN");
		double ok = attempts("OK");

		deliver(enqueue(Instant.now().minusSeconds(1), 0, 0));

		assertThat(count("herald.expired", "priority", "TXN")).isEqualTo(expired + 1);
		assertThat(attempts("OK")).isEqualTo(ok);
	}

	@Test
	void ourOwnRateLimitIsNeitherAnAttemptNorARetry() {
		doReturn(false).when(rateLimit).tryAcquireToken(any(), any());
		double denied = count("herald.ratelimit.denied", "provider", "primary", "priority", "TXN");
		double limited = attempts("RATE_LIMITED");
		double retries = retries();

		deliver(enqueue(null, 0, 0));

		assertThat(count("herald.ratelimit.denied", "provider", "primary", "priority", "TXN")).isEqualTo(denied + 1);
		assertThat(attempts("RATE_LIMITED")).isEqualTo(limited);
		assertThat(retries()).isEqualTo(retries);
	}

	@Test
	void aRowTakenOverDuringTheCallCountsTheCallButNoState() {
		Notification n = enqueue(null, 0, 0);
		// Another worker claims the row while this one is waiting for the provider.
		doAnswer(call -> {
			jdbc.update("update notifications set attempt_count = attempt_count + 1 where id = ?", n.getId());
			return call.callRealMethod();
		}).when(sim).sendRequest(any());
		double ok = attempts("OK");
		long sent = latencies();

		deliver(n);

		assertThat(attempts("OK")).isEqualTo(ok + 1);
		assertThat(latencies()).isEqualTo(sent);
	}

	@Test
	void inflightIsWhatTheWorkerHasInHand() {
		sim.configure(new Config(1000, 0, 0, 1000, false)); // slow enough to look while it is sending
		enqueue(null, 0, 0);
		relay.publishBatch(StreamName.TXN.key());

		worker.processBatch(StreamName.TXN); // returns once the send is started, not finished

		assertThat(inflight()).isEqualTo(1);
		assertThat(worker.awaitIdle(Duration.ofSeconds(10), StreamName.TXN)).isTrue();
		assertThat(inflight()).isZero();
	}

	private double inflight() {
		return registry.get("herald.worker.inflight").tag("priority", "TXN").gauge().value();
	}

	private double attempts(String outcome) {
		return count("herald.provider.attempts", "provider", "primary", "channel", "SMS", "outcome", outcome);
	}

	private double retries() {
		return count("herald.retries", "priority", "TXN");
	}

	private double dead(String reason) {
		return count("herald.dlq", "reason", reason, "priority", "TXN");
	}

	private double count(String name, String... tags) {
		return registry.get(name).tags(tags).counter().count();
	}

	private long latencies() {
		return registry.get("herald.dispatch.latency").tags("priority", "TXN").timer().count();
	}

	private Notification enqueue(Instant expiresAt, int attemptCount, int replayedAtAttempt) {
		Notification n = notifications.saveAndFlush(Notification.builder()
				.clientId("metrics-test")
				.idempotencyKey(UUID.randomUUID().toString())
				.requestHash(new byte[32])
				.channel(Channel.SMS)
				.priority(Priority.TXN)
				.recipient("+84901234567")
				.payload(new NotificationPayload("hello", null))
				.expiresAt(expiresAt)
				.attemptCount(attemptCount)
				.replayedAtAttempt(replayedAtAttempt)
				.build());
		outbox.saveAndFlush(OutboxEntry.builder().notificationId(n.getId()).stream(StreamName.TXN.key()).build());
		return n;
	}

	private void deliver(Notification n) {
		relay.publishBatch(StreamName.TXN.key());
		for (int i = 0; i < 20 && reload(n).getStatus() == NotificationStatus.QUEUED; i++) {
			worker.processBatch(StreamName.TXN);
			assertThat(worker.awaitIdle(Duration.ofSeconds(10), StreamName.TXN)).isTrue();
		}
	}

	private Notification reload(Notification n) {
		return notifications.findById(n.getId()).orElseThrow();
	}
}
