package io.github.tqha1011.herald_backend.outbox;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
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

    private static final int BATCH_SIZE = 50;

    @Scheduled(fixedDelay = 1000)
    public void publishBatch(){
        List<OutboxEntry> batch;
        do{
            batch = transactionTemplate.execute(tx -> {
                Instant now = Instant.now();
                List<OutboxEntry> entries = outboxRepository.findNotPublishedAndMark(BATCH_SIZE, now);
                for(OutboxEntry outbox : entries) {
                    Long notificationId = outbox.getNotificationId();
                    String stream = outbox.getStream();
                    redisTemplate.opsForStream().add(
                            stream,
                            Map.of("notificationId", notificationId.toString())
                    );
                }
                return entries;
            });
        }
        while(batch.size() == BATCH_SIZE);
    }
}
