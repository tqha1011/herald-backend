package io.github.tqha1011.herald_backend.outbox;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;

/**
 * Deletes published outbox rows once they are older than the retention, so the table does not grow
 * forever (spec 01). Nothing reads a row after the relay has published it.
 */
@Component
@RequiredArgsConstructor
public class OutboxCleanup {
	static final int BATCH_SIZE = 1000;
	/**
	 * The scheduled jobs run one after another on one thread, so a large backlog is left to later runs
	 * instead of holding up the retries. This still deletes up to 5,000 rows a second.
	 */
	static final int MAX_BATCHES = 50;

	private final OutboxRepository outboxRepository;
	private final TransactionTemplate transactionTemplate;
	private final OutboxProperties properties;

	@Scheduled(fixedDelay = 10_000)
	void deleteOldRows() {
		Instant before = Instant.now().minus(properties.retention());
		for (int batch = 0; batch < MAX_BATCHES; batch++) {
			int deleted = transactionTemplate.execute(tx -> outboxRepository.deletePublishedBefore(before, BATCH_SIZE));
			if (deleted < BATCH_SIZE) {
				return;
			}
		}
	}
}
