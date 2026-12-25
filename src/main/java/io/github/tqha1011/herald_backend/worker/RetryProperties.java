package io.github.tqha1011.herald_backend.worker;

import io.github.tqha1011.herald_backend.queue.StreamName;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Map;

@ConfigurationProperties("herald.retry")
public record RetryProperties(Map<StreamName, Policy> policies) {

    public record Policy(int maxAttempts, Duration delay, Backoff backoff){}
    public enum Backoff {
        FLAT, EXPONENTIAL
    }
}
