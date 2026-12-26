package io.github.tqha1011.herald_backend.provider.sim;

import io.github.tqha1011.herald_backend.provider.Outcome;
import io.github.tqha1011.herald_backend.notification.AttemptOutcome;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.provider.ProviderClient;
import io.github.tqha1011.herald_backend.provider.ProviderProperties;
import io.github.tqha1011.herald_backend.provider.SendRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.LongAdder;

/**
 * Fake provider: test double and ground truth for the lost/duplicated metric.
 * Kept in memory and cheap on purpose, so the benchmark measures Herald, not the simulator.
 *
 * <p>One simulator plays every provider. Behaviour, rate limit and dedupe are per provider, so one can
 * be broken while the other works. As the {@link ProviderClient} bean it is the primary.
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

    /** One (provider, channel) pair: the unit that is tuned and rate limited. */
    private record Integration(String provider, Channel channel) {
    }

    /** A request id as one provider knows it: providers cannot see what the others accepted. */
    private record Accepted(String provider, UUID requestId) {
    }

    private final ProviderProperties properties;

    private final ConcurrentHashMap<UUID, LongAdder> ledger = new ConcurrentHashMap<>();

    /** How many times each message really went out to its recipient. More than 1 is a duplicate. */
    private final ConcurrentHashMap<UUID, LongAdder> delivered = new ConcurrentHashMap<>();

    private final Set<Accepted> accepted = ConcurrentHashMap.newKeySet();

    // Tuned at runtime. An integration's own entry wins over the override, which wins over the properties.
    private final Map<Integration, Config> tuned = new ConcurrentHashMap<>();
    private volatile Config override;

    private final Map<Integration, Window> windows = new ConcurrentHashMap<>();

    @Override
    public String name() {
        return "primary";
    }

    @Override
    public Outcome sendRequest(SendRequest request) {
        return send(name(), request);
    }

    /** {@link #sendRequest} as seen by the provider called {@code provider}. */
    public Outcome send(String provider, SendRequest request) {
        Integration integration = new Integration(provider, request.channel());
        ledger.computeIfAbsent(request.requestId(), id -> new LongAdder()).increment();
        Config c = currentConfig(integration);

        if (request.recipient() == null || request.recipient().isBlank()) {
            return new Outcome(AttemptOutcome.REJECTED, 0, "recipient is blank", "INVALID_RECIPIENT");
        }
        if (!windows.computeIfAbsent(integration, i -> new Window()).allow(c.rateLimitPerSec())) {
            return new Outcome(AttemptOutcome.RATE_LIMITED, 0, "rate limit exceeded", "RATE_LIMITED");
        }

        if(c.dedupe && accepted.contains(new Accepted(provider, request.requestId()))){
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
            deliver(provider, request.requestId());
            return new Outcome(AttemptOutcome.TIMEOUT, c.latencyMs(), "no response", "TIMEOUT");
        }
        if (roll < c.timeoutRate() + c.errorRate()) {
            return new Outcome(AttemptOutcome.ERROR, c.latencyMs(), "simulated failure", "SIM_ERROR");
        }
        deliver(provider, request.requestId());
        return new Outcome(AttemptOutcome.OK, c.latencyMs(), null, null);
    }

    /** Tunes one (provider, channel) integration. */
    public void configure(String provider, Channel channel, Config config) {
        tuned.put(new Integration(provider, channel), config);
    }

    /** Tunes every integration at once; {@code null} goes back to the properties. */
    public void configure(Config config) {
        tuned.clear();
        this.override = config;
    }

    private Config currentConfig(Integration integration) {
        Config config = tuned.getOrDefault(integration, override);
        if (config != null) {
            return config;
        }
        return new Config(
                properties.latencyMs(),
                0,
                properties.rateTimeout().doubleValue(),
                Math.max(1, properties.rateLimitPerMinute() / 60),
                true);
    }

    /** How many times each request id reached any provider. */
    public Map<UUID, Long> ledger() {
        Map<UUID, Long> snapshot = new HashMap<>();
        ledger.forEach((id, count) -> snapshot.put(id, count.sum()));
        return snapshot;
    }

    /** How many times each request id was really sent on, all providers together. */
    public Map<UUID, Long> delivered() {
        Map<UUID, Long> snapshot = new HashMap<>();
        delivered.forEach((id, count) -> snapshot.put(id, count.sum()));
        return snapshot;
    }

    public void resetLedger() {
        ledger.clear();
        delivered.clear();
        accepted.clear();
    }

    private void deliver(String provider, UUID requestId) {
        accepted.add(new Accepted(provider, requestId));
        delivered.computeIfAbsent(requestId, id -> new LongAdder()).increment();
    }

    /** Fixed one-second window: cheap, and good enough for a simulator. */
    private static final class Window {
        private long second;
        private int count;

        synchronized boolean allow(int limitPerSec) {
            long now = System.currentTimeMillis() / 1000;
            if (now != second) {
                second = now;
                count = 0;
            }
            return ++count <= limitPerSec;
        }
    }
}
