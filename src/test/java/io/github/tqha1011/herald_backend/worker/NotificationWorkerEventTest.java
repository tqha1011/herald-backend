package io.github.tqha1011.herald_backend.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.circuitbreaker.CircuitState;
import io.github.tqha1011.herald_backend.circuitbreaker.ProviderCircuitBreaker;
import io.github.tqha1011.herald_backend.circuitbreaker.ProviderCircuitBreakers;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Notification;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;
import io.github.tqha1011.herald_backend.notification.NotificationRepository;
import io.github.tqha1011.herald_backend.notification.NotificationStatus;
import io.github.tqha1011.herald_backend.notification.Priority;
import io.github.tqha1011.herald_backend.outbox.OutboxEntry;
import io.github.tqha1011.herald_backend.outbox.OutboxRelay;
import io.github.tqha1011.herald_backend.outbox.OutboxRepository;
import io.github.tqha1011.herald_backend.provider.Outcome;
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient;
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient.Config;
import io.github.tqha1011.herald_backend.queue.StreamName;
import io.github.tqha1011.herald_backend.realtime.NotificationEvent;
import io.github.tqha1011.herald_backend.realtime.NotificationEvent.Stage;
import io.github.tqha1011.herald_backend.realtime.NotificationPublisher;

/** What the worker tells the demo page about one notification. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class NotificationWorkerEventTest {

	@MockitoBean
	NotificationPublisher publisher;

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
	TransactionTemplate tx;

	private boolean open;
	/** Runs while the worker holds the row, to stand in for another owner taking it away. */
	private Runnable meanwhile = () -> {
	};

	@BeforeEach
	void wire() {
		sim.configure(new Config(0, 0, 0, 1000, false));
		when(breakers.forChannel(anyLong(), anyString(), any())).thenReturn(new ProviderCircuitBreaker() {
			@Override
			public boolean tryAcquirePermit() {
				if (open) {
					meanwhile.run();
				}
				return !open;
			}

			@Override
			public void record(Outcome outcome) {
				meanwhile.run();
			}

			@Override
			public CircuitState state() {
				return open ? CircuitState.OPEN : CircuitState.CLOSED;
			}
		});
	}

	@AfterEach
	void resetProvider() {
		sim.configure(null);
	}

	@Test
	void sentNotificationReportsEachStep() {
		Notification n = enqueue("+84901234567", null);

		deliver(n);

		assertThat(eventsOf(n)).extracting(NotificationEvent::stage, NotificationEvent::provider, NotificationEvent::detail)
				.containsExactly(
						tuple(Stage.SENDING, null, null),
						tuple(Stage.PROVIDER_RESULT, "primary", "OK"),
						tuple(Stage.STATE_CHANGED, "primary", "SENT"));
	}

	@Test
	void failedCallReportsThatItWaitsForARetry() {
		sim.configure(new Config(0, 1, 0, 1000, false));
		Notification n = enqueue("+84901234567", null);

		deliver(n);

		assertThat(stateChangesOf(n)).containsExactly("RETRY_WAIT");
	}

	@Test
	void refusedCallReportsDead() {
		Notification n = enqueue(" ", null);

		deliver(n);

		assertThat(stateChangesOf(n)).containsExactly("DEAD");
	}

	@Test
	void expiredNotificationReportsExpired() {
		Notification n = enqueue("+84901234567", Instant.now().minusSeconds(5));

		deliver(n);

		assertThat(stateChangesOf(n)).containsExactly("EXPIRED");
	}

	@Test
	void noStateIsReportedForARowThatWasTakenAway() {
		Notification n = enqueue("+84901234567", null);
		meanwhile = () -> takeAway(n);

		deliver(n);

		assertThat(reload(n).getStatus()).isEqualTo(NotificationStatus.EXPIRED);
		assertThat(stateChangesOf(n)).isEmpty();
	}

	@Test
	void noBlockIsReportedForARowThatWasTakenAway() {
		Notification n = enqueue("+84901234567", null);
		open = true;
		meanwhile = () -> takeAway(n);

		deliver(n);

		assertThat(eventsOf(n)).extracting(NotificationEvent::stage).containsExactly(Stage.SENDING);
	}

	/** Moves the row on, so the worker's own update of attempt 1 matches nothing. */
	private void takeAway(Notification n) {
		tx.executeWithoutResult(s -> notifications.markExpired(n.getId(), 1, Instant.now()));
	}

	private List<NotificationEvent> eventsOf(Notification n) {
		var captor = ArgumentCaptor.forClass(NotificationEvent.class);
		verify(publisher, atLeast(0)).publish(captor.capture());
		return captor.getAllValues().stream().filter(e -> e.id().equals(n.getPublicId())).toList();
	}

	private List<String> stateChangesOf(Notification n) {
		return eventsOf(n).stream()
				.filter(e -> e.stage() == Stage.STATE_CHANGED)
				.map(NotificationEvent::detail)
				.toList();
	}

	private Notification enqueue(String recipient, Instant expiresAt) {
		Notification n = notifications.saveAndFlush(Notification.builder()
				.clientId("event-test")
				.idempotencyKey(UUID.randomUUID().toString())
				.requestHash(new byte[32])
				.channel(Channel.SMS)
				.priority(Priority.TXN)
				.recipient(recipient)
				.payload(new NotificationPayload("hello", null))
				.expiresAt(expiresAt)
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
}
