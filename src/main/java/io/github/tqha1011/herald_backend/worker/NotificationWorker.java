package io.github.tqha1011.herald_backend.worker;

import static io.github.tqha1011.herald_backend.queue.StreamName.GROUP;

import io.github.tqha1011.herald_backend.circuitbreaker.ProviderCircuitBreaker;
import io.github.tqha1011.herald_backend.circuitbreaker.ProviderCircuitBreakers;
import io.github.tqha1011.herald_backend.metrics.HeraldMetrics;
import io.github.tqha1011.herald_backend.notification.AttemptOutcome;
import io.github.tqha1011.herald_backend.notification.DeliveryAttemptRepository;
import io.github.tqha1011.herald_backend.notification.NotificationRepository;
import io.github.tqha1011.herald_backend.notification.NotificationStatus;
import io.github.tqha1011.herald_backend.provider.Outcome;
import io.github.tqha1011.herald_backend.provider.ProviderChannel;
import io.github.tqha1011.herald_backend.provider.ProviderChannelRepository;
import io.github.tqha1011.herald_backend.provider.ProviderClient;
import io.github.tqha1011.herald_backend.provider.SendRequest;
import io.github.tqha1011.herald_backend.queue.StreamName;
import io.github.tqha1011.herald_backend.ratelimit.RateLimitService;
import io.github.tqha1011.herald_backend.realtime.NotificationEvent;
import io.github.tqha1011.herald_backend.realtime.NotificationPublisher;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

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

    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final long MAX_RETRY_DELAY_MS = 60_000;
    private static final Duration MIN_IDLE = Duration.ofSeconds(60);
    private final DispatchRepository dispatchRepository;
    private final ProviderClient providerClient;
    private final TransactionTemplate transactionTemplate;
    private final NotificationRepository notificationRepository;
    private final DeliveryAttemptRepository deliveryAttemptRepository;
    private final ProviderChannelRepository providerChannelRepository;
    private final StringRedisTemplate redisTemplate;
    private final WorkerProperties workerProperties;
    private final RetryProperties retryProperties;
    private final ProviderCircuitBreakers circuitBreakers;
    private final RateLimitService rateLimitService;
    private final NotificationPublisher notificationPublisher;
    private final HeraldMetrics metrics;

    @Qualifier("secondaryProvider")
    private final ProviderClient secondaryProviderClient;

    /** Lives as long as the worker; {@link #permits} bounds how much runs on it. */
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<StreamName, Semaphore> permits = new EnumMap<>(StreamName.class);

    /**
     * Each stream gets its own group of this name. Runs before the first scheduled read.
     */
    @PostConstruct
    void init() {
        for (StreamName stream : workerProperties.streams()) {
            permits.put(stream, new Semaphore(workerProperties.concurrency().get(stream)));
            int limit = workerProperties.concurrency().get(stream);
            metrics.inflight(stream, () -> limit - permits.get(stream).availablePermits());
        }
        createGroups();
    }

    /** Create the consumer groups for each stream. */
    void createGroups() {
        for (StreamName stream : StreamName.values()) {
            try {
                // From "0" so entries published before the first worker started are still delivered.
                // Also creates the stream when it does not exist yet.
                redisTemplate.opsForStream().createGroup(stream.key(), ReadOffset.from("0"), GROUP);
            } catch (DataAccessException e) {
                String cause = NestedExceptionUtils.getMostSpecificCause(e).getMessage();
                if (cause == null || !cause.contains("BUSYGROUP")) {
                    throw e;
                }
            }
        }
    }

    /**
     * One read from one stream; each entry is handled on its own virtual thread. Returns once all are
     * started, not finished. Called in a loop by {@link WorkerLoop}, one thread per stream; only that
     * thread takes this stream's permits.
     */
    public void processBatch(StreamName stream) {
        Semaphore seats = permits.get(stream);
        // Wait for a free seat, then read no more than can start right away.
        seats.acquireUninterruptibly();
        seats.release();

        var records = redisTemplate.opsForStream().read(
                Consumer.from(GROUP, workerProperties.consumer()),
                StreamReadOptions.empty().count(seats.availablePermits()).block(Duration.ofSeconds(2)),
                StreamOffset.create(stream.key(), ReadOffset.lastConsumed()));
        for (var record : records) {
            submit(record, seats, stream);
        }
    }

    void reclaimStale(StreamName streamName) {
        int free = permits.get(streamName).availablePermits();
        if (free == 0) return; // worker has no free seats, so it is busy and cannot reclaim anything

        var ops = redisTemplate.opsForStream();

        // get the pending messages that have been idle for at least MIN_IDLE and limit to the number of free seats
        var pending = ops.pending(streamName.key(), GROUP, Range.unbounded(), free, MIN_IDLE);

        RecordId[] ids = pending.stream().map(PendingMessage::getId).toArray(RecordId[]::new);
        if (ids.length == 0) return;

        var records = ops.claim(streamName.key(), GROUP, workerProperties.consumer(), MIN_IDLE, ids);
        records.forEach(record -> submit(record, permits.get(streamName), streamName));
    }

    private void submit(MapRecord<String, Object, Object> record, Semaphore seats, StreamName streamName) {
        seats.acquireUninterruptibly();
        executor.submit(() -> {
            try {
                handle(record, streamName);
            } finally {
                seats.release();
            }
        });
    }

    /** Waits until no entry is in flight. False if that took longer than {@code timeout}. */
    boolean awaitIdle(Duration timeout, StreamName streamName) {
        var semaphore = permits.get(streamName);
        var permitsConcurrency = workerProperties.concurrency().get(streamName);
        try {
            if (!semaphore.tryAcquire(permitsConcurrency, timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                return false;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        semaphore.release(permitsConcurrency);
        return true;
    }

    private void handle(MapRecord<String, Object, Object> record, StreamName streamName) {
        try {
            Long notificationId = Long.valueOf((String) record.getValue().get("notificationId"));
            claim(notificationId).ifPresent(item -> {
                publish(item, streamName, NotificationEvent.Stage.SENDING, null, item.attemptCount(), null);
                dispatch(item, streamName);
            });
            // Also for a null item: there is nothing left to do with this entry.
            redisTemplate.opsForStream().acknowledge(GROUP, record);
        } catch (RuntimeException e) {
            // One bad entry must not abandon the rest. Not acknowledged, so it stays pending.
            log.error("Entry {} of {} could not be processed", record.getId(), record.getStream(), e);
        }
    }

    /**
     * Takes one notification for sending. Empty means it is not ours to send (a duplicate entry, or
     * already handled). Claims before reading, so the row lock taken by the UPDATE guarantees the
     * item carries this attempt's number.
     */
    private Optional<DispatchItem> claim(Long notificationId) {
        return transactionTemplate.execute(tx -> {
            Instant now = Instant.now();
            if (notificationRepository.claimForSending(notificationId, now, now.plus(LEASE)) == 0) {
                return Optional.empty();
            }
            return dispatchRepository.findByNotificationId(notificationId);
        });
    }

    private void dispatch(DispatchItem item, StreamName streamName) {
        // Read after the claim incremented it, so it already counts this call.
        int attemptNo = item.attemptCount();

        if (item.expiresAt() != null && !item.expiresAt().isAfter(Instant.now())) {
            // A code that arrives after it expired is worse than none, so no provider call and no attempt row.
            expire(item, attemptNo, streamName);
            return;
        }

        ProviderChannel integration = integrationFor(providerClient, item);
        var circuitBreaker = circuitBreakers.forChannel(
                integration.getId(), providerClient.name(), item.channel());

        if (!circuitBreaker.tryAcquirePermit()) {
            log.warn("Circuit breaker for {} is open, failing over attempt {} of notification {}",
                    integration.getId(), attemptNo, item.notificationId());
            failOver(item, streamName, attemptNo);
            return;
        }
        send(item, attemptNo, providerClient, integration, circuitBreaker, streamName);
    }

    /** Sends through the secondary. If its breaker refuses too, nothing is called and the item waits. */
    private void failOver(DispatchItem item, StreamName streamName, int attemptNo) {
        ProviderChannel secondIntegration = integrationFor(secondaryProviderClient, item);
        var circuitBreaker = circuitBreakers.forChannel(
                secondIntegration.getId(), secondaryProviderClient.name(), item.channel());

        if (!circuitBreaker.tryAcquirePermit()) {
            block(item, attemptNo, streamName, "circuit breaker open for secondary provider");
            return;
        }
        send(item, attemptNo, secondaryProviderClient, secondIntegration, circuitBreaker, streamName);
    }

    /** Resolved before the call, so a missing integration fails before anything is sent. */
    private ProviderChannel integrationFor(ProviderClient client, DispatchItem item) {
        return providerChannelRepository
                .findByProviderNameAndChannel(client.name(), item.channel())
                .orElseThrow(() -> new IllegalStateException(
                        "No provider_channels row for " + client.name() + "/" + item.channel()));
    }

    private void send(DispatchItem item, int attemptNo, ProviderClient client, ProviderChannel integration,
                      ProviderCircuitBreaker circuitBreaker, StreamName streamName) {

        boolean rateLimit = rateLimitService.tryAcquireToken(integration, streamName);
        if (!rateLimit) {
            metrics.rateLimited(client.name(), streamName);
            circuitBreaker.record(new Outcome(AttemptOutcome.RATE_LIMITED,
                    0, "rate limit exceeded", null));
            block(item, attemptNo, streamName, "rate limit exceeded for provider " + client.name());
            return;
        }
        Outcome outcome = client.sendRequest(SendRequest.of(
                item.publicId(), item.channel(), item.recipient(), item.subject(), item.body()));
        circuitBreaker.record(outcome);
        publish(item, streamName, NotificationEvent.Stage.PROVIDER_RESULT, client.name(), attemptNo, describe(outcome));
        finish(item, attemptNo, client.name(), integration, outcome, streamName);
    }

    /**
     * No provider was called, so there is no attempt row, and the round does not count against the retry
     * budget: an open breaker would otherwise kill a notification that was never sent.
     */
    private void block(DispatchItem item, int attemptNo, StreamName streamName, String reason) {
        Instant now = Instant.now();
        int used = attemptNo - item.replayedAtAttempt();
        Duration delay = retryDelay(used, retryProperties.policies().get(streamName));

        boolean updated = Boolean.TRUE.equals(transactionTemplate.execute(tx ->
                notificationRepository.markBlocked(item.notificationId(), attemptNo, now, now.plus(delay),
                        reason) > 0));
        if (!updated) {
            log.warn("Notification {} was blocked but the row is no longer ours", item.notificationId());
            return;
        }
        publish(item, streamName, NotificationEvent.Stage.BLOCKED, null, attemptNo, reason);
    }

    private void finish(DispatchItem item, int attemptNo, String provider, ProviderChannel integration,
                        Outcome outcome, StreamName streamName) {
        Instant now = Instant.now();
        Long id = item.notificationId();
        String error = describe(outcome);
        // Calls made since the last DLQ replay; attemptNo itself keeps counting.
        int used = attemptNo - item.replayedAtAttempt();
        RetryProperties.Policy policy = retryProperties.policies().get(streamName);

        NotificationStatus state = switch (outcome.status()) {
            case OK -> NotificationStatus.SENT;
            // Permanent refusal: retrying the same request would be refused the same way.
            case REJECTED -> NotificationStatus.DEAD;
            case TIMEOUT, ERROR, RATE_LIMITED -> used >= policy.maxAttempts()
                    ? NotificationStatus.DEAD : NotificationStatus.RETRY_WAIT;
        };
        String deadReason = outcome.status() == AttemptOutcome.REJECTED ? "permanent refusal: " : "retries exhausted: ";

        boolean updated = Boolean.TRUE.equals(transactionTemplate.execute(tx -> {
            // The call happened whether we still own the row, so the attempt is always recorded.
            deliveryAttemptRepository.create(id, attemptNo, integration.getId(),
                    outcome.status(), outcome.latencyMs(), outcome.errorCode());

            int rows = switch (state) {
                case SENT -> notificationRepository.markSent(id, attemptNo, now, provider);
                case DEAD -> dead(id, attemptNo, now, deadReason + error, provider);
                case RETRY_WAIT -> notificationRepository.markRetryWait(id, attemptNo, now,
                        now.plus(retryDelay(used, policy)), error, provider);
                default -> throw new IllegalStateException("A provider call cannot lead to " + state);
            };
            return rows > 0;
        }));

        // The call was made and its row written, whoever owns the notification now.
        metrics.providerAttempt(provider, item.channel(), outcome.status());

        if (!updated) {
            log.warn("Notification {} attempt {} finished as {} but the row is no longer ours; state left unchanged",
                    id, attemptNo, outcome.status());
            return;
        }
        countState(item, streamName, state, outcome, now);
        publish(item, streamName, NotificationEvent.Stage.STATE_CHANGED, provider, attemptNo, state.name());
    }

    /** Only for a state change that committed, so a row that was taken over is not counted twice. */
    private void countState(DispatchItem item, StreamName streamName, NotificationStatus state, Outcome outcome,
                            Instant now) {
        switch (state) {
            // A replayed one is left out: its age is mostly time spent dead.
            case SENT -> {
                if (item.replayedAtAttempt() == 0) {
                    metrics.dispatched(streamName, Duration.between(item.createdAt(), now));
                }
            }
            case RETRY_WAIT -> metrics.retried(streamName);
            case DEAD -> metrics.died(streamName, outcome.status() == AttemptOutcome.REJECTED
                    ? HeraldMetrics.DeadReason.REJECTED : HeraldMetrics.DeadReason.RETRIES_EXHAUSTED);
            default -> throw new IllegalStateException("A provider call cannot lead to " + state);
        }
    }

    /** Only after the change it reports has committed. */
    private void publish(DispatchItem item, StreamName streamName, NotificationEvent.Stage stage, String provider,
                         int attemptNo, String detail) {
        notificationPublisher.publish(
                NotificationEvent.of(item.publicId(), streamName, stage, provider, attemptNo, detail));
    }

    private int dead(Long id, int attemptNo, Instant now, String error, String provider) {
        return transactionTemplate.execute(tx -> {
            if (notificationRepository.markDead(id, attemptNo, now, error, provider) == 0) {
                log.warn("Notification {} attempt {} marked dead but the row is no longer ours", id, attemptNo);
                return 0;
            } else {
                dispatchRepository.pushOutboxToDlq(id, StreamName.DLQ.key());
                return 1;
            }
        });
    }

    private void expire(DispatchItem item, int attemptNo, StreamName streamName) {
        boolean updated = Boolean.TRUE.equals(transactionTemplate.execute(tx ->
                notificationRepository.markExpired(item.notificationId(), attemptNo, Instant.now()) > 0));
        if (!updated) {
            log.warn("Notification {} expired but the row is no longer ours", item.notificationId());
            return;
        }
        metrics.expired(streamName);
        publish(item, streamName, NotificationEvent.Stage.STATE_CHANGED, null, attemptNo,
                NotificationStatus.EXPIRED.name());
    }

    /**
     * Full jitter: a random wait between 0 and a ceiling, so calls that failed together do not come back
     * together. The ceiling stays at the policy's delay ({@code FLAT}) or doubles with every attempt
     * ({@code EXPONENTIAL}).
     */
    private Duration retryDelay(int attemptNo, RetryProperties.Policy policy) {
        long base = policy.delay().toMillis();
        long ceiling = switch (policy.backoff()) {
            case FLAT -> base;
            case EXPONENTIAL -> base << Math.min(attemptNo - 1, 20);
        };
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(Math.min(ceiling, MAX_RETRY_DELAY_MS) + 1));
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
