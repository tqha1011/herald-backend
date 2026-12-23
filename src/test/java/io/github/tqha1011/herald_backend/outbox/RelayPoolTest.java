package io.github.tqha1011.herald_backend.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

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
import io.github.tqha1011.herald_backend.queue.StreamName;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RelayPoolTest {

	@Autowired
	RelayPool poller;

	@Autowired
	NotificationRepository notifications;

	@Autowired
	OutboxRepository outbox;

	@Autowired
	TransactionTemplate tx;

	@Test
	void requeuesADueRetryOnceOnItsOwnStream() {
		Notification due = waitingForRetry(Duration.ofSeconds(-1));

		poller.requeueDue();
		poller.requeueDue();

		assertThat(outboxRowsOf(due)).extracting(OutboxEntry::getStream).containsExactly(StreamName.OTP.key());
		assertThat(notifications.findById(due.getId()).orElseThrow().getNextAttemptAt()).isNull();
	}

	@Test
	void leavesARetryThatIsNotDueYet() {
		Notification later = waitingForRetry(Duration.ofMinutes(5));

		poller.requeueDue();

		assertThat(outboxRowsOf(later)).isEmpty();
		assertThat(notifications.findById(later.getId()).orElseThrow().getNextAttemptAt()).isNotNull();
	}

	/** Goes through the real transitions: claimed, then failed with the next attempt {@code in} from now. */
	private Notification waitingForRetry(Duration in) {
		Notification n = notifications.saveAndFlush(Notification.builder()
				.clientId("retry-test")
				.idempotencyKey(UUID.randomUUID().toString())
				.requestHash(new byte[32])
				.channel(Channel.SMS)
				.priority(Priority.OTP)
				.recipient("+84901234567")
				.payload(new NotificationPayload("hi", null))
				.build());
		tx.executeWithoutResult(status -> {
			Instant now = Instant.now();
			notifications.claimForSending(n.getId(), now, now.plusSeconds(30));
			notifications.markRetryWait(n.getId(), 1, now, now.plus(in), "timeout", "primary");
		});
		return n;
	}

	private List<OutboxEntry> outboxRowsOf(Notification n) {
		return outbox.findAll().stream().filter(row -> row.getNotificationId().equals(n.getId())).toList();
	}
}
