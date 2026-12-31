package io.github.tqha1011.herald_backend.metrics;

import io.github.tqha1011.herald_backend.notification.NotificationRepository;
import io.github.tqha1011.herald_backend.notification.NotificationStatus;
import io.github.tqha1011.herald_backend.outbox.OutboxRepository;
import io.github.tqha1011.herald_backend.queue.StreamName;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import static io.github.tqha1011.herald_backend.queue.StreamName.GROUP;

@Slf4j
@Component
@RequiredArgsConstructor
public class MetricSampler {

    private final Map<StreamName, AtomicReference<Double>> lag = new EnumMap<>(StreamName.class);
    private final Map<StreamName, AtomicReference<Double>> queueDepth = new EnumMap<>(StreamName.class);
    private final Map<NotificationStatus, AtomicReference<Double>> notificationStatus = new EnumMap<>(NotificationStatus.class);
    private static final List<StreamName> LANES =
            List.of(StreamName.OTP, StreamName.TXN, StreamName.MARKETING);
    private static final List<NotificationStatus> STATUSES =
            List.of(NotificationStatus.SENDING, NotificationStatus.RETRY_WAIT, NotificationStatus.DEAD);
    private final HeraldMetrics metrics;
    private final OutboxRepository outboxRepository;
    private final StringRedisTemplate redisTemplate;
    private final NotificationRepository notificationRepository;

    @PostConstruct
    void register(){
        for(StreamName streamName : LANES){
            var value = new AtomicReference<>(Double.NaN);
            lag.put(streamName, value);
            metrics.outboxLag(streamName, value::get);

            var depthValue = new AtomicReference<>(Double.NaN);
            queueDepth.put(streamName, depthValue);
            metrics.queueDepth(streamName, depthValue::get);
        }

        for(NotificationStatus status : STATUSES){
            var value = new AtomicReference<>(Double.NaN);
            notificationStatus.put(status, value);
            metrics.notificationStatus(status, value::get);
        }
    }

    @Scheduled(fixedDelay = 5_000)
    void sample(){
        Instant now = Instant.now();
        lag.forEach(((streamName, doubleAtomicReference) -> {
            try {
                double age = outboxRepository.oldestUnpublishedAge(streamName.key(), now)
                        .orElse(0.0);
                doubleAtomicReference.set(age);
            }
            catch (Exception e) {
                log.warn("Could not sample the outbox lag of {}", streamName, e);
                doubleAtomicReference.set(Double.NaN);
            }
        }));

        queueDepth.forEach((streamName, doubleAtomicReference) -> {
            try {
                double depth = queueDepth(streamName);
                doubleAtomicReference.set(depth);
            }
            catch (Exception e) {
                log.warn("Could not sample the queue depth of {}", streamName, e);
                doubleAtomicReference.set(Double.NaN);
            }
        });

        try {
            var counts = notificationRepository.countCurrent();
            notificationStatus.get(NotificationStatus.SENDING).set((double) counts.getSending());
            notificationStatus.get(NotificationStatus.RETRY_WAIT).set((double) counts.getRetryWait());
            notificationStatus.get(NotificationStatus.DEAD).set((double) counts.getDead());
        }
        catch (Exception e) {
            log.warn("Could not sample the current notification counts", e);
            notificationStatus.values().forEach(box -> box.set(Double.NaN));
        }
    }

    /** Returns the number of messages in the Redis stream that have not been acknowledged by any worker. */
    private double queueDepth(StreamName streamName){
        return redisTemplate.opsForStream().groups(streamName.key()).stream()
                .filter(gr -> gr.groupName().equals(GROUP))
                .findFirst()
                .map(gr -> {
                    Number lag = (Number) gr.getRaw().get("lag");
                    return gr.pendingCount() + (lag != null ? lag.longValue() : 0);
                })
                .orElse(0L);
    }
}


