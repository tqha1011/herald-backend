package io.github.tqha1011.herald_backend.outbox;


import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;

@Component
@RequiredArgsConstructor
public class Reconciler {
    private static final int BATCH_SIZE = 100;
    private final OutboxRepository outboxRepository;
    private final TransactionTemplate transactionTemplate;
    private final ReconcilerProperties properties;

    // handle the case where a notification stuck due to redis crash
    @Scheduled(fixedDelay = 10000)
    void reconcile(){
        int reconciled;
        do{
            Instant now = Instant.now();
            reconciled = transactionTemplate.execute(tx ->
                    outboxRepository.reconciler(now, now.minus(properties.staleAfter()), BATCH_SIZE));
        }
        while(reconciled == BATCH_SIZE);
    }
}
