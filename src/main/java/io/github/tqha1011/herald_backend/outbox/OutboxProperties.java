package io.github.tqha1011.herald_backend.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** {@code retention}: how long a published outbox row is kept before it is deleted. */
@ConfigurationProperties("herald.outbox")
public record OutboxProperties(Duration retention) {
}
