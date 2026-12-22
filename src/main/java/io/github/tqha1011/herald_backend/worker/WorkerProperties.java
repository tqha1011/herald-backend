package io.github.tqha1011.herald_backend.worker;

import io.github.tqha1011.herald_backend.queue.StreamName;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * Which lanes this instance serves. The same jar runs as the OTP worker or the shared worker.
 *
 * @param streams  read order within one batch follows this list
 * @param consumer name inside the consumer group; must differ between running instances
 * @param concurrency most entries handled at the same time
 */
@ConfigurationProperties("herald.worker")
public record WorkerProperties(boolean enabled, List<StreamName> streams, String consumer, int concurrency) {
}
