package io.github.tqha1011.herald_backend.metrics;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.notification.*;
import io.github.tqha1011.herald_backend.outbox.OutboxEntry;
import io.github.tqha1011.herald_backend.outbox.OutboxRelay;
import io.github.tqha1011.herald_backend.outbox.OutboxRepository;
import io.github.tqha1011.herald_backend.queue.StreamName;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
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
        assertThat(depth("OTP")).isEqualTo(before + 1); // 1 message in lag 

        redis.opsForStream().read(Consumer.from(StreamName.GROUP, "sampler-test"),
                StreamOffset.create(StreamName.OTP.key(), ReadOffset.lastConsumed()));
        sampler.sample();
        assertThat(depth("OTP")).isEqualTo(before + 1); // still 1 because the message is pending
    }

    private double lag(String stream) {
        return meterRegistry.get("herald.outbox.lag.seconds").tag("stream", stream).gauge().value();
    }

    private double depth(String stream) {
        return meterRegistry.get("herald.queue.depth").tag("stream", stream).gauge().value();
    }
}
