package io.github.tqha1011.herald_backend.worker;

import io.github.tqha1011.herald_backend.queue.StreamName;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

/**
 * Runs the worker with one thread per stream, so a full lane never stops the others from being read. A blocking stream read must not sit on the scheduler thread,
 * which fixed-delay jobs such as the outbox relay share.
 */
@Component
@ConditionalOnProperty(name = "herald.worker.enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
class WorkerLoop implements SmartLifecycle {

	private static final Duration ERROR_BACKOFF = Duration.ofSeconds(1);
	private static final Duration STOP_TIMEOUT = Duration.ofSeconds(10);
	private static final Duration RECLAIM_EVERY = Duration.ofSeconds(30);

	private final NotificationWorker worker;
	private final WorkerProperties workerProperties;
	private final List<Thread> threads = new ArrayList<>();
	private volatile boolean running;

	@Override
	public void start() {
		running = true;
		for (StreamName stream : workerProperties.streams()) {
			threads.add(Thread.ofVirtual()
					.name("worker-" + stream.name().toLowerCase())
					.start(() -> run(stream)));
		}
	}

	private void run(StreamName stream) {
		long nextReclaim = System.nanoTime();
		boolean failed = false;
		while (running) {
			try {
				// If the last round failed, create the groups again: a Redis that lost its data has lost
				// them too, and every read would fail with NOGROUP. Harmless when they exist (BUSYGROUP).
				// Inside the try, so it is simply retried while Redis is still down.
				if(failed){
					worker.createGroups();
					failed = false;
				}
				if(System.nanoTime() - nextReclaim >= 0){
					worker.reclaimStale(stream);
					nextReclaim = System.nanoTime() + RECLAIM_EVERY.toNanos();
				}
				worker.processBatch(stream);
			}
			catch (RuntimeException e) {
				failed = true;
				log.error("Worker for {} failed, retrying in {}", stream.key(), ERROR_BACKOFF, e);
				LockSupport.parkNanos(ERROR_BACKOFF.toNanos());
			}
		}
	}

	/** No interrupt: batches in progress finish, and a blocked read returns within its timeout. */
	@Override
	public void stop() {
		running = false;
		try {
			for (Thread thread : threads) {
				thread.join(STOP_TIMEOUT);
			}
			// Here, not at bean destruction: Redis and the database are still up to finish and ack.
			for (StreamName stream : workerProperties.streams()) {
				if (!worker.awaitIdle(STOP_TIMEOUT, stream)) {
					log.warn("Stopping with entries of {} still in flight; they stay pending", stream.key());
				}
			}
			threads.clear();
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
