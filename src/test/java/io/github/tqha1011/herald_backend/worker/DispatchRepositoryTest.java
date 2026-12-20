package io.github.tqha1011.herald_backend.worker;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Notification;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;
import io.github.tqha1011.herald_backend.notification.NotificationRepository;
import io.github.tqha1011.herald_backend.notification.Priority;
import io.github.tqha1011.herald_backend.outbox.OutboxEntry;
import io.github.tqha1011.herald_backend.outbox.OutboxRepository;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class DispatchRepositoryTest {

	@Autowired
	DispatchRepository dispatch;

	@Autowired
	NotificationRepository notifications;

	@Autowired
	OutboxRepository outbox;

	@Autowired
	TransactionTemplate tx;

	private OutboxEntry enqueue(String key) {
		Notification n = notifications.saveAndFlush(Notification.builder()
				.clientId("dispatch-test")
				.idempotencyKey(key)
				.requestHash(new byte[32])
				.channel(Channel.EMAIL)
				.priority(Priority.TXN)
				.recipient("a@example.com")
				.payload(new NotificationPayload("hello", "greeting"))
				.build());
		return outbox.saveAndFlush(OutboxEntry.builder().notificationId(n.getId()).stream("notif:txn").build());
	}

	@Test
	void returnsJoinedRowsOldestFirstAndSkipsPublished() {
		OutboxEntry first = enqueue("join-1");
		OutboxEntry second = enqueue("join-2");

		// The DB is shared with other tests, so look at our rows only.
		List<DispatchItem> items = tx.execute(s -> dispatch.findUnpublished(1000)).stream()
				.filter(i -> i.outboxId().equals(first.getId()) || i.outboxId().equals(second.getId()))
				.toList();

		assertThat(items).extracting(DispatchItem::outboxId).containsExactly(first.getId(), second.getId());
		DispatchItem item = items.getFirst();
		assertThat(item.notificationId()).isEqualTo(first.getNotificationId());
		assertThat(item.publicId()).isNotNull();
		assertThat(item.channel()).isEqualTo(Channel.EMAIL);
		assertThat(item.recipient()).isEqualTo("a@example.com");
		assertThat(item.body()).isEqualTo("hello");
		assertThat(item.subject()).isEqualTo("greeting");
	}

	@Test
	void concurrentClaimersNeverGetTheSameRow() throws Exception {
		enqueue("lock-1");
		CountDownLatch firstHolds = new CountDownLatch(1);
		CountDownLatch secondDone = new CountDownLatch(1);

		Thread holder = Thread.ofVirtual().start(() -> tx.executeWithoutResult(s -> {
			dispatch.findUnpublished(1000);
			firstHolds.countDown();
			try {
				secondDone.await(10, TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}));

		assertThat(firstHolds.await(10, TimeUnit.SECONDS)).isTrue();
		List<DispatchItem> heldByFirst = tx.execute(s -> dispatch.findUnpublished(1000));
		secondDone.countDown();
		holder.join();

		// The first transaction still holds every row it saw, so the second must get none of them.
		assertThat(heldByFirst).isEmpty();
	}
}
