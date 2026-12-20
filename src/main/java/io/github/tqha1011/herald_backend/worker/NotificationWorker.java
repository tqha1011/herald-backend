package io.github.tqha1011.herald_backend.worker;

import io.github.tqha1011.herald_backend.notification.NotificationRepository;
import io.github.tqha1011.herald_backend.provider.ProviderClient;
import io.github.tqha1011.herald_backend.provider.SendRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class NotificationWorker {

    private static final int BATCH_SIZE = 50;

    private final DispatchRepository dispatchRepository;
    private final ProviderClient providerClient;
    private final TransactionTemplate transactionTemplate;
    private final NotificationRepository notificationRepository;

    @Scheduled(fixedDelay = 1000)
    void processBatch() {
        List<DispatchItem> batch;
        Instant now = Instant.now();
        do {
            batch = transactionTemplate.execute(tx -> {
                List<DispatchItem> items = dispatchRepository.findUnpublished(BATCH_SIZE);

                var notificationIds = items.stream().map(DispatchItem::notificationId).toList();
                var outboxIds = items.stream().map(DispatchItem::outboxId).toList();
                dispatchRepository.markOutboxSent(outboxIds, now);
                notificationRepository.markNotificationSent(notificationIds, now, now.plusSeconds(30));

                return items;
            });
        }
        while (batch.size() == BATCH_SIZE);
    }


    private void sendToProvider(List<DispatchItem> items) {
        for(DispatchItem item : items){

            var outcome = providerClient.sendRequest(SendRequest.of(
                    UUID.randomUUID(),
                    item.channel(),
                    item.recipient(),
                    item.subject(),
                    item.body()
            ));
        }
    }
}