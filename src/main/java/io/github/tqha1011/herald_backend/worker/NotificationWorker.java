package io.github.tqha1011.herald_backend.worker;

import io.github.tqha1011.herald_backend.notification.DeliveryAttemptRepository;
import io.github.tqha1011.herald_backend.notification.NotificationRepository;
import io.github.tqha1011.herald_backend.provider.Outcome;
import io.github.tqha1011.herald_backend.provider.ProviderChannel;
import io.github.tqha1011.herald_backend.provider.ProviderChannelRepository;
import io.github.tqha1011.herald_backend.provider.ProviderClient;
import io.github.tqha1011.herald_backend.provider.ProviderProperties;
import io.github.tqha1011.herald_backend.provider.SendRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Phase 1 worker: polls the outbox, calls the provider, records the attempt and the new state.
 *
 * <p>One notification goes through three steps, and the provider call is never inside a transaction:
 * <ol>
 *   <li>claim (one transaction per batch): lock outbox rows, mark them taken, take a lease on each
 *       notification and start its attempt;</li>
 *   <li>call the provider;</li>
 *   <li>finish (one small transaction): append the {@code delivery_attempts} row and move the state.</li>
 * </ol>
 * A crash between 1 and 3 leaves the notification in SENDING with an expiring lease; recovering it
 * is the reconciler's job (Phase 3).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class NotificationWorker {

    private static final int BATCH_SIZE = 50;
    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final long MAX_RETRY_DELAY_MS = 60_000;

    private final DispatchRepository dispatchRepository;
    private final ProviderClient providerClient;
    private final TransactionTemplate transactionTemplate;
    private final NotificationRepository notificationRepository;
    private final DeliveryAttemptRepository deliveryAttemptRepository;
    private final ProviderChannelRepository providerChannelRepository;
    private final ProviderProperties properties;

    /** Only scheduled when {@code herald.worker.enabled=true}; see SchedulingConfig. */
    @Scheduled(fixedDelay = 1000)
    public void processBatch() {
        Claim claim;
        do {
            claim = claimBatch();
            for (DispatchItem item : claim.items()) {
                try {
                    dispatch(item);
                } catch (RuntimeException e) {
                    // One bad notification must not abandon the rest of the batch. It stays in SENDING
                    // and its lease runs out.
                    log.error("Notification {} could not be dispatched", item.notificationId(), e);
                }
            }
        } while (claim.fetched() == BATCH_SIZE);
    }

    /** What one claim transaction returned: rows fetched, and the notifications this worker now owns. */
    private record Claim(int fetched, List<DispatchItem> items) {
    }

    private Claim claimBatch() {
        return transactionTemplate.execute(tx -> {
            Instant now = Instant.now();
            List<DispatchItem> fetched = dispatchRepository.findUnpublished(BATCH_SIZE);
            if (fetched.isEmpty()) {
                return new Claim(0, List.of());
            }

            dispatchRepository.markOutboxSent(fetched.stream().map(DispatchItem::outboxId).toList(), now);

            // Only notifications whose update touched a row are ours; the others changed state already.
            List<DispatchItem> owned = new ArrayList<>();
            for (DispatchItem item : fetched) {
                if (notificationRepository.claimForSending(item.notificationId(), now, now.plus(LEASE)) == 1) {
                    owned.add(item);
                }
            }
            return new Claim(fetched.size(), owned);
        });
    }

    private void dispatch(DispatchItem item) {
        // item.attemptCount() was read before the claim incremented it, so this call is the next one.
        int attemptNo = item.attemptCount() + 1;

        if (item.expiresAt() != null && !item.expiresAt().isAfter(Instant.now())) {
            // A code that arrives after it expired is worse than none, so no provider call and no attempt row.
            expire(item, attemptNo);
            return;
        }

        // Resolved before the call, so a missing integration fails before anything is sent.
        ProviderChannel integration = providerChannelRepository
                .findByProviderNameAndChannel(providerClient.name(), item.channel())
                .orElseThrow(() -> new IllegalStateException(
                        "No provider_channels row for " + providerClient.name() + "/" + item.channel()));

        Outcome outcome = providerClient.sendRequest(SendRequest.of(
                item.publicId(), item.channel(), item.recipient(), item.subject(), item.body()));

        finish(item, attemptNo, integration, outcome);
    }

    private void finish(DispatchItem item, int attemptNo, ProviderChannel integration, Outcome outcome) {
        Instant now = Instant.now();
        Long id = item.notificationId();
        String provider = providerClient.name();
        String error = describe(outcome);

        transactionTemplate.executeWithoutResult(tx -> {
            // The call happened whether we still own the row, so the attempt is always recorded.
            deliveryAttemptRepository.create(id, attemptNo, integration.getId(),
                    outcome.status(), outcome.latencyMs(), outcome.errorCode());

            int updated = switch (outcome.status()) {
                case OK -> notificationRepository.markSent(id, attemptNo, now, provider);
                // Permanent refusal: retrying the same request would be refused the same way.
                case REJECTED -> notificationRepository.markDead(id, attemptNo, now, error, provider);
                case TIMEOUT, ERROR, RATE_LIMITED -> attemptNo >= properties.maxRetries()
                        ? notificationRepository.markDead(id, attemptNo, now, "retries exhausted: " + error, provider)
                        : notificationRepository.markRetryWait(id, attemptNo, now,
                                now.plus(retryDelay(attemptNo)), error, provider);
            };

            if (updated == 0) {
                log.warn("Notification {} attempt {} finished as {} but the row is no longer ours; state left unchanged",
                        id, attemptNo, outcome.status());
            }
        });
    }

    private void expire(DispatchItem item, int attemptNo) {
        transactionTemplate.executeWithoutResult(tx -> {
            if (notificationRepository.markExpired(item.notificationId(), attemptNo, Instant.now()) == 0) {
                log.warn("Notification {} expired but the row is no longer ours", item.notificationId());
            }
        });
    }

    /** {@code maxRetries} caps the total number of calls per notification. Phase 3 adds full jitter. */
    private Duration retryDelay(int attemptNo) {
        long ms = (long) properties.retryDelayMs() << Math.min(attemptNo - 1, 20);
        return Duration.ofMillis(Math.min(ms, MAX_RETRY_DELAY_MS));
    }

    private static String describe(Outcome outcome) {
        String code = outcome.errorCode();
        String message = outcome.errorMessage();
        if (code == null && message == null) {
            return outcome.status().name();
        }
        return code == null ? message : message == null ? code : code + ": " + message;
    }
}
