package io.github.tqha1011.herald_backend.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.core.StringRedisTemplate;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Notification;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;
import io.github.tqha1011.herald_backend.notification.NotificationRepository;
import io.github.tqha1011.herald_backend.notification.Priority;
import io.github.tqha1011.herald_backend.queue.StreamName;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class OutboxRelayTest {

	@Autowired
	OutboxRelay relay;

	@Autowired
	NotificationRepository notifications;

	@Autowired
	OutboxRepository outbox;

	@Autowired
	StringRedisTemplate redis;

	@Test
	void publishesEachRowOnce() {
		Notification n = notifications.saveAndFlush(Notification.builder()
				.clientId("relay-test")
				.idempotencyKey(UUID.randomUUID().toString())
				.requestHash(new byte[32])
				.channel(Channel.SMS)
				.priority(Priority.TXN)
				.recipient("+84901234567")
				.payload(new NotificationPayload("hi", null))
				.build());
		OutboxEntry row = outbox.saveAndFlush(OutboxEntry.builder()
				.notificationId(n.getId())
				.stream(StreamName.TXN.key())
				.build());

		relay.publishBatch(StreamName.TXN.key());
		relay.publishBatch(StreamName.TXN.key());

		assertThat(outbox.findById(row.getId()).orElseThrow().getPublishedAt()).isNotNull();
		assertThat(redis.opsForStream().range(StreamName.TXN.key(), Range.unbounded()))
				.filteredOn(r -> n.getId().toString().equals(r.getValue().get("notificationId")))
				.hasSize(1);
	}
}
