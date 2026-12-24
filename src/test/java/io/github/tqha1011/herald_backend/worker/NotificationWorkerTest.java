package io.github.tqha1011.herald_backend.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.RedisStreamCommands.XClaimOptions;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.notification.AttemptOutcome;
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
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient;
import io.github.tqha1011.herald_backend.queue.StreamName;
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient.Config;

/**
 * Runs the worker by hand (the scheduler is off in tests) against the real simulator and Postgres.
 * The DB is shared with other test classes, so every assertion looks at this test's own notification.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class NotificationWorkerTest {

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
	StringRedisTemplate redis;

	@Autowired
	TransactionTemplate tx;

	@BeforeEach
	void healthyProvider() {
		sim.configure(new Config(0, 0, 0, 1000, false));
	}

	@AfterEach
	void resetProvider() {
		sim.configure(null);
	}

	private Notification enqueue(String recipient, Instant expiresAt, int attemptCount) {
		return enqueue(recipient, expiresAt, attemptCount, 0);
	}

	private Notification enqueue(String recipient, Instant expiresAt, int attemptCount, int replayedAtAttempt) {
		Notification n = notifications.saveAndFlush(Notification.builder()
				.clientId("worker-test")
				.idempotencyKey(UUID.randomUUID().toString())
				.requestHash(new byte[32])
				.channel(Channel.SMS)
				.priority(Priority.TXN)
				.recipient(recipient)
				.payload(new NotificationPayload("hello", null))
				.expiresAt(expiresAt)
				.attemptCount(attemptCount)
				.replayedAtAttempt(replayedAtAttempt)
				.build());
		outbox.saveAndFlush(OutboxEntry.builder().notificationId(n.getId()).stream("notif:txn").build());
		return n;
	}

	/**
	 * Relays the outbox, then runs the worker until it has reached this notification. The streams are
	 * shared with other tests, so one batch may not get that far.
	 */
	private void deliver(Notification n) {
		relay.publishBatch(StreamName.TXN.key());
		for (int i = 0; i < 20 && reload(n).getStatus() == NotificationStatus.QUEUED; i++) {
			processOnce();
		}
	}

	/** One read, then wait for the entries it started. */
	private void processOnce() {
		worker.processBatch(StreamName.TXN);
		assertThat(worker.awaitIdle(Duration.ofSeconds(10), StreamName.TXN)).isTrue();
	}

	/** Leaves the row as a worker that died mid-send would: SENDING, attempt 1, with this lease. */
	private void claimAndAbandon(Notification n, Instant leaseUntil) {
		assertThat(claim(n, leaseUntil)).isEqualTo(1);
	}

	private int claim(Notification n, Instant leaseUntil) {
		return tx.execute(s -> notifications.claimForSending(n.getId(), Instant.now(), leaseUntil));
	}

	private Notification reload(Notification n) {
		return notifications.findById(n.getId()).orElseThrow();
	}

	private List<DeliveryAttempt> attemptsOf(Notification n) {
		return attempts.findByNotificationIdOrderByAttemptNoAsc(n.getId());
	}

	private List<OutboxEntry> dlqOf(Notification n){
		return outbox.findAll().stream()
				.filter(e -> e.getNotificationId().equals(n.getId()))
				.filter(e -> e.getStream().equals(StreamName.DLQ.key()))
				.toList();
	}

	@Test
	void okIsSentAndRecordedAsAttemptOne() {
		Notification n = enqueue("+84901234567", null, 0);

		deliver(n);

		Notification done = reload(n);
		assertThat(done.getStatus()).isEqualTo(NotificationStatus.SENT);
		assertThat(done.getSentAt()).isNotNull();
		assertThat(done.getLeaseUntil()).isNull();
		assertThat(done.getLastProvider()).isEqualTo("primary");
		assertThat(dlqOf(n)).isEmpty();
		assertThat(attemptsOf(n)).singleElement().satisfies(a -> {
			assertThat(a.getAttemptNo()).isEqualTo(1);
			assertThat(a.getOutcome()).isEqualTo(AttemptOutcome.OK);
		});
		// The ledger is the provider's side of the story: it saw the public id exactly once.
		assertThat(sim.ledger()).containsEntry(n.getPublicId(), 1L);
	}

	@Test
	void transientFailureWaitsForRetry() {
		sim.configure(new Config(0, 1, 0, 1000, false));
		Notification n = enqueue("+84901234567", null, 0);

		deliver(n);

		Notification waiting = reload(n);
		assertThat(waiting.getStatus()).isEqualTo(NotificationStatus.RETRY_WAIT);
		assertThat(waiting.getAttemptCount()).isEqualTo(1);
		assertThat(waiting.getNextAttemptAt()).isAfter(Instant.now().minusSeconds(1));
		assertThat(waiting.getLastError()).contains("SIM_ERROR");
		assertThat(attemptsOf(n)).singleElement().satisfies(a -> {
			assertThat(a.getAttemptNo()).isEqualTo(1);
			assertThat(a.getOutcome()).isEqualTo(AttemptOutcome.ERROR);
		});
		assertThat(dlqOf(n)).isEmpty();
	}

	@Test
	void rejectionIsPermanent() {
		Notification n = enqueue(" ", null, 0);

		deliver(n);

		Notification dead = reload(n);
		assertThat(dead.getStatus()).isEqualTo(NotificationStatus.DEAD);
		assertThat(dead.getLastError()).contains("INVALID_RECIPIENT");
		assertThat(attemptsOf(n)).singleElement()
				.extracting(DeliveryAttempt::getOutcome).isEqualTo(AttemptOutcome.REJECTED);
		assertThat(dlqOf(n).size()).isEqualTo(1);
	}

	@Test
	void lastAllowedAttemptFailingIsDead() {
		sim.configure(new Config(0, 1, 0, 1000, false));
		// maxRetries is 3 in application.yaml, and two attempts were already used.
		Notification n = enqueue("+84901234567", null, 2);

		deliver(n);

		Notification dead = reload(n);
		assertThat(dead.getStatus()).isEqualTo(NotificationStatus.DEAD);
		assertThat(dead.getLastError()).startsWith("retries exhausted");
		assertThat(attemptsOf(n)).singleElement().satisfies(a -> assertThat(a.getAttemptNo()).isEqualTo(3));
		assertThat(dlqOf(n).size()).isEqualTo(1);
	}

	@Test
	void replayedNotificationGetsAFreshRetryBudget() {
		sim.configure(new Config(0, 1, 0, 1000, false));
		// Three attempts used before the replay: this is the first of the new budget, not the fourth.
		Notification n = enqueue("+84901234567", null, 3, 3);

		deliver(n);

		assertThat(reload(n).getStatus()).isEqualTo(NotificationStatus.RETRY_WAIT);
		assertThat(attemptsOf(n)).singleElement().satisfies(a -> assertThat(a.getAttemptNo()).isEqualTo(4));
		assertThat(dlqOf(n)).isEmpty();
	}

	@Test
	void expiredNotificationIsNeverSent() {
		Notification n = enqueue("+84901234567", Instant.now().minusSeconds(5), 0);

		deliver(n);

		assertThat(reload(n).getStatus()).isEqualTo(NotificationStatus.EXPIRED);
		assertThat(attemptsOf(n)).isEmpty();
		assertThat(sim.ledger()).doesNotContainKey(n.getPublicId());
	}

	@Test
	void outboxRowIsTakenSoNothingIsSentTwice() {
		Notification n = enqueue("+84901234567", null, 0);

		deliver(n);
		relay.publishBatch(StreamName.TXN.key());
		processOnce();

		assertThat(attemptsOf(n)).hasSize(1);
		assertThat(sim.ledger()).containsEntry(n.getPublicId(), 1L);
	}

	@Test
	void expiredLeaseIsTakenOverAndSent() {
		Notification n = enqueue("+84901234567", null, 0);
		claimAndAbandon(n, Instant.now().minusSeconds(1));

		relay.publishBatch(StreamName.TXN.key());
		for (int i = 0; i < 20 && reload(n).getStatus() == NotificationStatus.SENDING; i++) {
			processOnce();
		}

		assertThat(reload(n).getStatus()).isEqualTo(NotificationStatus.SENT);
		assertThat(attemptsOf(n)).singleElement().satisfies(a -> assertThat(a.getAttemptNo()).isEqualTo(2));
	}

	@Test
	void claimNeverReachesPastItsOwnNotification() {
		Notification sent = enqueue("+84901234567", null, 0);
		deliver(sent);
		Notification abandoned = enqueue("+84901234567", null, 0);
		claimAndAbandon(abandoned, Instant.now().minusSeconds(1));

		// A duplicate entry for a notification that is already done, while another one has a dead lease.
		int claimed = claim(sent, Instant.now().plusSeconds(30));

		assertThat(claimed).isZero();
		assertThat(reload(sent).getStatus()).isEqualTo(NotificationStatus.SENT);
		assertThat(reload(abandoned).getAttemptCount()).isEqualTo(1);
	}

	@Test
	void entryOfADeadConsumerIsReclaimedOnceItHasIdledLongEnough() {
		Notification n = enqueue("+84901234567", null, 0);
		claimAndAbandon(n, Instant.now().minusSeconds(1));
		while (relay.publishBatch(StreamName.TXN.key()) > 0) {
		}
		// Another consumer takes the entry and never acknowledges it.
		var ops = redis.opsForStream();
		var mine = ops.read(Consumer.from("workers", "dead"), StreamReadOptions.empty().count(1000),
						StreamOffset.create(StreamName.TXN.key(), ReadOffset.lastConsumed()))
				.stream()
				.filter(r -> n.getId().toString().equals(r.getValue().get("notificationId")))
				.findFirst().orElseThrow().getId();

		worker.reclaimStale(StreamName.TXN);
		assertThat(worker.awaitIdle(Duration.ofSeconds(10), StreamName.TXN)).isTrue();
		// Just delivered, so its owner may still be working on it.
		assertThat(reload(n).getStatus()).isEqualTo(NotificationStatus.SENDING);

		// Age the entry instead of waiting out the minimum idle time.
		ops.claim(StreamName.TXN.key(), "workers", "dead",
				XClaimOptions.minIdle(Duration.ZERO).ids(mine).idle(Duration.ofMinutes(2)));
		worker.reclaimStale(StreamName.TXN);
		assertThat(worker.awaitIdle(Duration.ofSeconds(10), StreamName.TXN)).isTrue();

		assertThat(reload(n).getStatus()).isEqualTo(NotificationStatus.SENT);
		assertThat(ops.pending(StreamName.TXN.key(), "workers", Range.closed(mine.getValue(), mine.getValue()), 1))
				.isEmpty();
	}

	@Test
	void liveLeaseIsNotReclaimed(){
		// arrange: a notification that is claim -> sending and abandoned with a live lease
		Notification n = enqueue("+84901234567", null, 0);
		claimAndAbandon(n, Instant.now().plusSeconds(30));

		var row = claim(n, Instant.now());
		assertThat(row).isEqualTo(0); // the claim did not take over the live lease
		assertThat(reload(n).getStatus()).isEqualTo(NotificationStatus.SENDING);
		assertThat(reload(n).getAttemptCount()).isEqualTo(1);
	}
}
