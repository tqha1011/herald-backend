package io.github.tqha1011.herald_backend.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.circuitbreaker.CircuitState;
import io.github.tqha1011.herald_backend.circuitbreaker.ProviderCircuitBreaker;
import io.github.tqha1011.herald_backend.circuitbreaker.ProviderCircuitBreakers;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.DeliveryAttempt;
import io.github.tqha1011.herald_backend.notification.DeliveryAttemptRepository;
import io.github.tqha1011.herald_backend.notification.Notification;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;
import io.github.tqha1011.herald_backend.notification.NotificationRepository;
import io.github.tqha1011.herald_backend.notification.NotificationStatus;
import io.github.tqha1011.herald_backend.notification.Priority;
import io.github.tqha1011.herald_backend.outbox.OutboxEntry;
import io.github.tqha1011.herald_backend.outbox.OutboxRelay;
import io.github.tqha1011.herald_backend.outbox.OutboxRepository;
import io.github.tqha1011.herald_backend.provider.Outcome;
import io.github.tqha1011.herald_backend.provider.ProviderChannelRepository;
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient;
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient.Config;
import io.github.tqha1011.herald_backend.queue.StreamName;

/**
 * What the worker does when a breaker refuses a call. The registry is replaced so each test says which
 * provider is cut off, and no breaker state leaks into the next one.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class NotificationWorkerFailoverTest {

	@MockitoBean
	ProviderCircuitBreakers breakers;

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

	@Autowired
	DeliveryAttemptRepository attempts;

	@Autowired
	ProviderChannelRepository providerChannels;

	private final FixedBreaker primary = new FixedBreaker();
	private final FixedBreaker secondary = new FixedBreaker();

	@BeforeEach
	void wireBreakers() {
		sim.configure(new Config(0, 0, 0, 1000, false));
		when(breakers.forChannel(eq(channelId("primary")), anyString(), any())).thenReturn(primary);
		when(breakers.forChannel(eq(channelId("secondary")), anyString(), any())).thenReturn(secondary);
	}

	@AfterEach
	void resetProvider() {
		sim.configure(null);
	}

	@Test
	void openPrimarySendsThroughSecondary() {
		primary.open = true;
		Notification n = enqueue(0);

		deliver(n);

		Notification done = reload(n);
		assertThat(done.getStatus()).isEqualTo(NotificationStatus.SENT);
		assertThat(done.getLastProvider()).isEqualTo("secondary");
		assertThat(attemptsOf(n)).singleElement()
				.extracting(DeliveryAttempt::getProviderChannelId).isEqualTo(channelId("secondary"));
		assertThat(secondary.recorded).hasSize(1);
		assertThat(primary.recorded).isEmpty();
	}

	@Test
	void bothOpenWaitsForRetryWithoutCallingAnyProvider() {
		primary.open = true;
		secondary.open = true;
		Notification n = enqueue(0);

		deliver(n);

		Notification waiting = reload(n);
		assertThat(waiting.getStatus()).isEqualTo(NotificationStatus.RETRY_WAIT);
		assertThat(waiting.getNextAttemptAt()).isNotNull();
		assertThat(waiting.getLeaseUntil()).isNull();
		assertThat(waiting.getLastProvider()).isNull();
		assertThat(waiting.getLastError()).contains("circuit breaker");
		assertThat(attemptsOf(n)).isEmpty();
		assertThat(sim.ledger()).doesNotContainKey(n.getPublicId());
	}

	@Test
	void blockedRoundDoesNotUseTheRetryBudget() {
		primary.open = true;
		secondary.open = true;
		// TXN allows 3 attempts and two were already used, so counting this round would use up the last.
		Notification n = enqueue(2);

		deliver(n);

		Notification waiting = reload(n);
		assertThat(waiting.getStatus()).isEqualTo(NotificationStatus.RETRY_WAIT);
		// The attempt number still moves on, to fence a slow worker, but the budget used does not.
		assertThat(waiting.getAttemptCount()).isEqualTo(3);
		assertThat(waiting.getAttemptCount() - waiting.getReplayedAtAttempt()).isEqualTo(2);
	}

	private long channelId(String provider) {
		return providerChannels.findByProviderNameAndChannel(provider, Channel.SMS).orElseThrow().getId();
	}

	private Notification enqueue(int attemptCount) {
		Notification n = notifications.saveAndFlush(Notification.builder()
				.clientId("failover-test")
				.idempotencyKey(UUID.randomUUID().toString())
				.requestHash(new byte[32])
				.channel(Channel.SMS)
				.priority(Priority.TXN)
				.recipient("+84901234567")
				.payload(new NotificationPayload("hello", null))
				.attemptCount(attemptCount)
				.build());
		outbox.saveAndFlush(
				OutboxEntry.builder().notificationId(n.getId()).stream(StreamName.TXN.key()).build());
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

	private List<DeliveryAttempt> attemptsOf(Notification n) {
		return attempts.findByNotificationIdOrderByAttemptNoAsc(n.getId());
	}

	/** Refuses every call while {@link #open}, and keeps what was recorded on it. */
	private static class FixedBreaker implements ProviderCircuitBreaker {

		volatile boolean open;
		final List<Outcome> recorded = new ArrayList<>();

		@Override
		public boolean tryAcquirePermit() {
			return !open;
		}

		@Override
		public synchronized void record(Outcome outcome) {
			recorded.add(outcome);
		}

		@Override
		public CircuitState state() {
			return open ? CircuitState.OPEN : CircuitState.CLOSED;
		}
	}
}
