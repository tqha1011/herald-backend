package io.github.tqha1011.herald_backend.worker;

import io.github.tqha1011.herald_backend.queue.StreamName;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Map;

@ConfigurationProperties("herald.retry")
public record RetryProperties(Map<StreamName, Policy> policies) {

    /** Compact constructor: runs when the config is bound, so a gap stops the startup, not a send. */
    public RetryProperties {
        for (StreamName stream : new StreamName[] { StreamName.OTP, StreamName.TXN, StreamName.MARKETING }) {
            if (policies == null || policies.get(stream) == null) {
                throw new IllegalArgumentException("herald.retry.policies has no entry for " + stream.name());
            }
        }
    }

    public record Policy(int maxAttempts, Duration delay, Backoff backoff) {
        public Policy {
            if (maxAttempts < 1 || delay == null || backoff == null) {
                throw new IllegalArgumentException("a retry policy needs max-attempts >= 1, delay and backoff");
            }
        }
    }

    public enum Backoff {
        FLAT, EXPONENTIAL
    }
}
