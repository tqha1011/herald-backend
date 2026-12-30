package io.github.tqha1011.herald_backend.metrics;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.notification.*;
import io.github.tqha1011.herald_backend.outbox.OutboxRelay;
import io.github.tqha1011.herald_backend.queue.StreamName;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
public class MetricSamplerTest {
    @Autowired
    MetricSampler sampler;

    @Autowired
    MeterRegistry meterRegistry;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    NotificationService service;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    OutboxRelay relay;

    @Autowired
    NotificationRepository notifications;


    @Test
    void outboxUnpublishedIsInGauge() {
        jdbc.update("update outbox set published_at = now() where published_at is null");
        service.create(new NewNotification("sampler-" + UUID.randomUUID(), "lag", Channel.SMS,
                Priority.OTP, "+84901234567", new NotificationPayload("hello", null), null));
        jdbc.update("update outbox set created_at = now() - interval '1 minute' where published_at is null");

        sampler.sample();

        assertThat(lag("OTP")).isBetween(60.0, 70.0);
        assertThat(lag("TXN")).isEqualTo(0.0);
    }

    @Test
    void queueDepthCountsUnreadAndPendingEntries() {
        jdbc.update("update outbox set published_at = now() where published_at is null");
        sampler.sample();
        double before = depth("OTP");

        service.create(new NewNotification("sampler-" + UUID.randomUUID(), "depth", Channel.SMS,
                Priority.OTP, "+84901234567", new NotificationPayload("hello", null), null));
        relay.publishBatch(StreamName.OTP.key());
        sampler.sample();
        assertThat(depth("OTP")).isEqualTo(before + 1); // 1 message in lag 4

        redis.opsForStream().read(Consumer.from(StreamName.GROUP, "sampler-test"),
                StreamOffset.create(StreamName.OTP.key(), ReadOffset.lastConsumed()));
        sampler.sample();
        assertThat(depth("OTP")).isEqualTo(before + 1); // still 1 because the message is pending
    }

    @Test
    void notificationStatusCountsSendingRetryWaitAndDead() {
        sampler.sample();
        double beforeSending = status(NotificationStatus.SENDING);
        double beforeRetryWait = status(NotificationStatus.RETRY_WAIT);
        double beforeDead = status(NotificationStatus.DEAD);

        save(NotificationStatus.SENDING);
        save(NotificationStatus.RETRY_WAIT);
        save(NotificationStatus.RETRY_WAIT);
        save(NotificationStatus.DEAD);
        save(NotificationStatus.DEAD);
        save(NotificationStatus.DEAD);
        sampler.sample();

        assertThat(status(NotificationStatus.SENDING)).isEqualTo(beforeSending + 1);
        assertThat(status(NotificationStatus.RETRY_WAIT)).isEqualTo(beforeRetryWait + 2);
        assertThat(status(NotificationStatus.DEAD)).isEqualTo(beforeDead + 3);
    }

    private double lag(String stream) {
        return meterRegistry.get("herald.outbox.lag.seconds").tag("stream", stream).gauge().value();
    }

    private double depth(String stream) {
        return meterRegistry.get("herald.queue.depth").tag("stream", stream).gauge().value();
    }

    private double status(NotificationStatus status) {
        return meterRegistry.get("herald.notifications.status").tag("status", status.name()).gauge().value();
    }

    private void save(NotificationStatus status) {
        notifications.saveAndFlush(Notification.builder()
                .clientId("sampler-test")
                .idempotencyKey(UUID.randomUUID().toString())
                .requestHash(new byte[32])
                .channel(Channel.SMS)
                .priority(Priority.TXN)
                .recipient("+84901234567")
                .payload(new NotificationPayload("hello", null))
                .status(status)
                .build());
    }
}
