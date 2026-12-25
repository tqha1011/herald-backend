package io.github.tqha1011.herald_backend.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Notification;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;
import io.github.tqha1011.herald_backend.notification.NotificationRepository;
import io.github.tqha1011.herald_backend.notification.NotificationStatus;
import io.github.tqha1011.herald_backend.notification.Priority;
import io.github.tqha1011.herald_backend.outbox.OutboxEntry;
import io.github.tqha1011.herald_backend.outbox.OutboxRepository;
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient;
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient.Config;
import io.github.tqha1011.herald_backend.queue.StreamName;

/**
 * Redis loses everything while messages wait in it. Relay, worker loops and reconciler run for real,
 * on this class's own containers, so flushing Redis cannot disturb other tests.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = { "herald.worker.enabled=true", "herald.reconciler.stale-after=2s" })
@DirtiesContext
class RedisDataLossTest {

	@Autowired
	NotificationRepository notifications;

	@Autowired
	OutboxRepository outbox;

	@Autowired
	SimProviderClient sim;

	@Autowired
	StringRedisTemplate redis;

	@Autowired
	TransactionTemplate tx;

	@Test
	void everyNotificationIsStillSentAfterRedisLosesItsData() {
		// Slow and without dedupe: a backlog builds up, and a second send would be counted.
		sim.configure(new Config(500, 0, 0, 1000, false));
		List<Notification> accepted = IntStream.range(0, 200).mapToObj(i -> enqueue()).toList();
		await(Duration.ofSeconds(20), () -> countOf(NotificationStatus.SENDING, accepted) > 0
				&& outbox.findAll().stream().allMatch(row -> row.getPublishedAt() != null));
		// Without a backlog at this point the test would prove nothing.
		assertThat(countOf(NotificationStatus.QUEUED, accepted)).isPositive();

		redis.execute((RedisCallback<Object>) connection -> {
			connection.serverCommands().flushAll();
			return null;
		});

		await(Duration.ofSeconds(60), () -> countOf(NotificationStatus.SENT, accepted) == accepted.size());
		assertThat(accepted).allSatisfy(n -> assertThat(sim.delivered()).containsEntry(n.getPublicId(), 1L));
	}

	private Notification enqueue() {
		return tx.execute(status -> {
			Notification n = notifications.saveAndFlush(Notification.builder()
					.clientId("redis-loss-test")
					.idempotencyKey(UUID.randomUUID().toString())
					.requestHash(new byte[32])
					.channel(Channel.SMS)
					.priority(Priority.TXN)
					.recipient("+84901234567")
					.payload(new NotificationPayload("hi", null))
					.build());
			outbox.saveAndFlush(OutboxEntry.builder().notificationId(n.getId()).stream(StreamName.TXN.key()).build());
			return n;
		});
	}

	private long countOf(NotificationStatus status, List<Notification> accepted) {
		return notifications.findAllById(accepted.stream().map(Notification::getId).toList()).stream()
				.filter(n -> n.getStatus() == status)
				.count();
	}

	private static void await(Duration timeout, BooleanSupplier done) {
		Instant deadline = Instant.now().plus(timeout);
		while (!done.getAsBoolean()) {
			assertThat(Instant.now()).as("not reached within %s", timeout).isBefore(deadline);
			try {
				Thread.sleep(100);
			}
			catch (InterruptedException e) {
				throw new IllegalStateException(e);
			}
		}
	}
}
