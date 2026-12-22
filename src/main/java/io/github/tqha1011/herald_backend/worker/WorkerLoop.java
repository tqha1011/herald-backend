package io.github.tqha1011.herald_backend.worker;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.locks.LockSupport;

/**
 * Runs the worker on its own thread. A blocking stream read must not sit on the scheduler thread,
 * which fixed-delay jobs such as the outbox relay share.
 */
@Component
@ConditionalOnProperty(name = "herald.worker.enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
class WorkerLoop implements SmartLifecycle {

	private static final Duration ERROR_BACKOFF = Duration.ofSeconds(1);
	private static final Duration STOP_TIMEOUT = Duration.ofSeconds(10);

	private final NotificationWorker worker;
	private volatile boolean running;
	private Thread thread;

	@Override
	public void start() {
		running = true;
		thread = Thread.ofVirtual().name("worker-loop").start(this::run);
	}

	private void run() {
		while (running) {
			try {
				worker.processBatch();
			}
			catch (RuntimeException e) {
				log.error("Worker loop failed, retrying in {}", ERROR_BACKOFF, e);
				LockSupport.parkNanos(ERROR_BACKOFF.toNanos());
			}
		}
	}

	/** No interrupt: the batch in progress finishes, and a blocked read returns within its timeout. */
	@Override
	public void stop() {
		running = false;
		try {
			thread.join(STOP_TIMEOUT);
			// Here, not at bean destruction: Redis and the database are still up to finish and ack.
			if (!worker.awaitIdle(STOP_TIMEOUT)) {
				log.warn("Stopping with entries still in flight; they stay pending");
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	@Override
	public boolean isRunning() {
		return running;
	}
}
