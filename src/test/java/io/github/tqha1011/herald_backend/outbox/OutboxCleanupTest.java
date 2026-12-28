package io.github.tqha1011.herald_backend.outbox;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Notification;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;
import io.github.tqha1011.herald_backend.notification.NotificationRepository;
import io.github.tqha1011.herald_backend.notification.Priority;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class OutboxCleanupTest {

	@Autowired
	OutboxCleanup cleanup;

	@Autowired
	NotificationRepository notifications;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void deletesRowsPublishedLongerAgoThanTheRetention() {
		long id = notification();
		publishedRows(id, "25 hours", 1);

		cleanup.deleteOldRows();

		assertThat(rowsOf(id)).isZero();
	}

	@Test
	void keepsRowsPublishedWithinTheRetention() {
		long id = notification();
		publishedRows(id, "23 hours", 1);

		cleanup.deleteOldRows();

		assertThat(rowsOf(id)).isEqualTo(1);
	}

	@Test
	void keepsAnUnpublishedRowHoweverOld() {
		long id = notification();
		jdbc.update("insert into outbox (notification_id, stream, created_at) values (?, 'notif:txn', now() - interval '30 days')", id);

		cleanup.deleteOldRows();

		assertThat(rowsOf(id)).isEqualTo(1);
	}

	@Test
	void clearsMoreThanOneBatchInOneRun() {
		long id = notification();
		publishedRows(id, "25 hours", OutboxCleanup.BATCH_SIZE * 2 + 1);

		cleanup.deleteOldRows();

		assertThat(rowsOf(id)).isZero();
	}

	@Test
	void leavesTheRestForTheNextRunSoTheOtherJobsAreNotHeldUp() {
		long id = notification();
		publishedRows(id, "25 hours", OutboxCleanup.BATCH_SIZE * OutboxCleanup.MAX_BATCHES + 1);

		cleanup.deleteOldRows();

		assertThat(rowsOf(id)).isEqualTo(1);
		cleanup.deleteOldRows();
		assertThat(rowsOf(id)).isZero();
	}

	private long notification() {
		return notifications.saveAndFlush(Notification.builder()
				.clientId("cleanup-test")
				.idempotencyKey(UUID.randomUUID().toString())
				.requestHash(new byte[32])
				.channel(Channel.SMS)
				.priority(Priority.TXN)
				.recipient("+84901234567")
				.payload(new NotificationPayload("hello", null))
				.build()).getId();
	}

	private void publishedRows(long notificationId, String age, int count) {
		jdbc.update("""
				insert into outbox (notification_id, stream, published_at)
				select ?, 'notif:txn', now() - cast(? as interval) from generate_series(1, ?)""",
				notificationId, age, count);
	}

	private int rowsOf(long notificationId) {
		return jdbc.queryForObject("select count(*) from outbox where notification_id = ?", Integer.class, notificationId);
	}
}
