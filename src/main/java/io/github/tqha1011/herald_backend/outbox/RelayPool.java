package io.github.tqha1011.herald_backend.outbox;


import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;

/**
 * Wakes notifications in RETRY_WAIT once their time has come: they go back into the outbox and take
 * the same path as a new one. Safe to run on several instances, the rows are taken with SKIP LOCKED.
 */
@Component
@RequiredArgsConstructor
public class RelayPool {

    private static final int BATCH_SIZE = 100;

    private final OutboxRepository outboxRepository;
    private final TransactionTemplate transactionTemplate;

    @Scheduled(fixedDelay = 1000)
    public void requeueDue() {
        int requeued;
        do {
            requeued = transactionTemplate.execute(tx -> outboxRepository.requeueDueRetries(Instant.now(), BATCH_SIZE));
        }
        while (requeued == BATCH_SIZE);
    }
}
