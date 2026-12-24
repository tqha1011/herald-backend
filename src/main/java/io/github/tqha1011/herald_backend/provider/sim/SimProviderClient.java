package io.github.tqha1011.herald_backend.provider.sim;

import io.github.tqha1011.herald_backend.provider.Outcome;
import io.github.tqha1011.herald_backend.notification.AttemptOutcome;
import io.github.tqha1011.herald_backend.provider.ProviderClient;
import io.github.tqha1011.herald_backend.provider.ProviderProperties;
import io.github.tqha1011.herald_backend.provider.SendRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;

/**
 * Fake provider: test double and ground truth for the lost/duplicated metric.
 * Kept in memory and cheap on purpose, so the benchmark measures Herald, not the simulator.
 *
 * <p>Every request is recorded in the {@link #ledger()} by request id <em>before</em> anything else
 * happens, so rejected, rate-limited and timed-out requests are counted too.
 */
@Service
@RequiredArgsConstructor
public class SimProviderClient implements ProviderClient {

    /** Runtime-tunable behaviour. Rates are 0..1; timeout and error are checked in that order. */
    public record Config(int latencyMs, double errorRate, double timeoutRate, int rateLimitPerSec,
                         boolean dedupe) {
    }

    private final ProviderProperties properties;

    private final ConcurrentHashMap<UUID, LongAdder> ledger = new ConcurrentHashMap<>();

    /** How many times each message really went out to its recipient. More than 1 is a duplicate. */
    private final ConcurrentHashMap<UUID, LongAdder> delivered = new ConcurrentHashMap<>();

    // null until someone tunes the simulator at runtime; then it wins over the properties.
    private volatile Config override;

    // Fixed one-second window: cheap, and good enough for a simulator.
    private long windowSecond;
    private int windowCount;

    @Override
    public String name() {
        return "primary";
    }

    @Override
    public Outcome sendRequest(SendRequest request) {
        ledger.computeIfAbsent(request.requestId(), id -> new LongAdder()).increment();
        Config c = currentConfig();

        if (request.recipient() == null || request.recipient().isBlank()) {
            return new Outcome(AttemptOutcome.REJECTED, 0, "recipient is blank", "INVALID_RECIPIENT");
        }
        if (!allow(c.rateLimitPerSec())) {
            return new Outcome(AttemptOutcome.RATE_LIMITED, 0, "rate limit exceeded", "RATE_LIMITED");
        }

        if(c.dedupe && delivered.containsKey(request.requestId())){
            // provider has already accepted this request id, so it is a duplicate.
            // This is not an error, but the caller should not expect a second delivery.
            return new Outcome(AttemptOutcome.OK, 0 , null,null);
        }

        try {
            Thread.sleep(c.latencyMs());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Outcome(AttemptOutcome.ERROR, c.latencyMs(), "interrupted", "INTERRUPTED");
        }

        double roll = ThreadLocalRandom.current().nextDouble();
        if (roll < c.timeoutRate()) {
            // Sent, but the answer never comes back: the case a retry would duplicate.
            deliver(request.requestId());
            return new Outcome(AttemptOutcome.TIMEOUT, c.latencyMs(), "no response", "TIMEOUT");
        }
        if (roll < c.timeoutRate() + c.errorRate()) {
            return new Outcome(AttemptOutcome.ERROR, c.latencyMs(), "simulated failure", "SIM_ERROR");
        }
        deliver(request.requestId());
        return new Outcome(AttemptOutcome.OK, c.latencyMs(), null, null);
    }

    public void configure(Config config) {
        this.override = config;
    }

    private Config currentConfig() {
        Config tuned = override;
        if (tuned != null) {
            return tuned;
        }
        return new Config(
                properties.latencyMs(),
                0,
                properties.rateTimeout().doubleValue(),
                Math.max(1, properties.rateLimitPerMinute() / 60),
                true);
    }

    /** How many times each request id reached this provider. */
    public Map<UUID, Long> ledger() {
        Map<UUID, Long> snapshot = new HashMap<>();
        ledger.forEach((id, count) -> snapshot.put(id, count.sum()));
        return snapshot;
    }

    /** How many times each request id was really sent on. */
    public Map<UUID, Long> delivered() {
        Map<UUID, Long> snapshot = new HashMap<>();
        delivered.forEach((id, count) -> snapshot.put(id, count.sum()));
        return snapshot;
    }

    public void resetLedger() {
        ledger.clear();
        delivered.clear();
    }

    private void deliver(UUID requestId) {
        delivered.computeIfAbsent(requestId, id -> new LongAdder()).increment();
    }

    private synchronized boolean allow(int limitPerSec) {
        long second = System.currentTimeMillis() / 1000;
        if (second != windowSecond) {
            windowSecond = second;
            windowCount = 0;
        }
        return ++windowCount <= limitPerSec;
    }
}
