package io.github.tqha1011.herald_backend.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Turns @Scheduled on only when {@code herald.worker.enabled=true}. Tests set it to false so the
 * worker does not consume rows behind their back; they call the worker directly instead.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "herald.worker.enabled", havingValue = "true")
class SchedulingConfig {
}
