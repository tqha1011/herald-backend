package io.github.tqha1011.herald_backend.outbox;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class OutboxRelay {
    private final OutboxRepository outboxRepository;
    private final StringRedisTemplate redisTemplate;
    private final TransactionTemplate transactionTemplate;

    static final int BATCH_SIZE = 50;

    /** Publishes up to {@link #BATCH_SIZE} rows of one stream and returns how many it took. */
    public int publishBatch(String stream){
        return transactionTemplate.execute(tx -> {
            Instant now = Instant.now();
            List<OutboxEntry> entries = outboxRepository.findNotPublishedAndMark(stream,BATCH_SIZE, now);
            for(OutboxEntry outbox : entries) {
                Long notificationId = outbox.getNotificationId();
                redisTemplate.opsForStream().add(
                        stream,
                        Map.of("notificationId", notificationId.toString())
                );
            }
            return entries.size();
        });
    }
}
