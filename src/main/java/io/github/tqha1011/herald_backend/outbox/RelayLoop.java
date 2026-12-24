package io.github.tqha1011.herald_backend.outbox;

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

@Component
@ConditionalOnProperty(name = "herald.worker.enabled", havingValue = "true")
@RequiredArgsConstructor
@Slf4j
public class RelayLoop implements SmartLifecycle {
    private static final Duration POLL_INTERVAL = Duration.ofSeconds(1);
    /** The wait for the next poll is part of dispatch latency, so the OTP lane polls more often. */
    private static final Duration OTP_POLL_INTERVAL = Duration.ofMillis(100);
    private static final Duration STOP_TIMEOUT = Duration.ofSeconds(10);

    private final OutboxRelay outboxRelay;
    private static final List<StreamName> STREAMS = List.of(StreamName.OTP, StreamName.TXN, StreamName.MARKETING,
            StreamName.DLQ);
    private final List<Thread> threads = new ArrayList<>();
    private volatile boolean running = false;

    @Override
    public void start() {
        running = true;
        for(StreamName streamName : STREAMS) {
            threads.add(Thread.ofVirtual()
                    .name("outbox-relay-" + streamName.name().toLowerCase())
                    .start(() -> run(streamName)));
        }
    }

    private void run(StreamName streamName) {
        Duration idleWait = streamName == StreamName.OTP ? OTP_POLL_INTERVAL : POLL_INTERVAL;
        while(running){
            // A failure always waits the long interval, so an outage does not flood the log.
            Duration wait = POLL_INTERVAL;
            try{
                // A full batch means there is more waiting: go again without sleeping.
                if(outboxRelay.publishBatch(streamName.key()) == OutboxRelay.BATCH_SIZE) {
                    continue;
                }
                wait = idleWait;
            }
            catch (RuntimeException e){
                log.error("Outbox relay for {} failed, retrying", streamName.key(), e);
            }
            LockSupport.parkNanos(wait.toNanos());
        }
    }

    @Override
    public void stop() {
        running = false;
        threads.forEach(LockSupport::unpark);
        try {
            // No interrupt: the batch in progress commits while Redis and the database are still up.
            for(Thread thread : threads) {
                if(!thread.join(STOP_TIMEOUT)) {
                    log.warn("{} did not stop within {}", thread.getName(), STOP_TIMEOUT);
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
