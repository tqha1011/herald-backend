package io.github.tqha1011.herald_backend.provider;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;

@ConfigurationProperties("herald.provider")
public record ProviderProperties(
        int latencyMs,
        int maxRetries,
        int retryDelayMs,
        BigDecimal rateTimeout,
        int rateLimitPerMinute,
        String baseUrl,
        int connectTimeoutMs,
        int readTimeoutMs
) {
}
