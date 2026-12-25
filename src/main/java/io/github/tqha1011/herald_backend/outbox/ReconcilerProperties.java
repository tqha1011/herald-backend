package io.github.tqha1011.herald_backend.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** {@code staleAfter}: how long an unfinished notification may stay untouched before it is re-enqueued. */
@ConfigurationProperties("herald.reconciler")
public record ReconcilerProperties(Duration staleAfter) {
}
