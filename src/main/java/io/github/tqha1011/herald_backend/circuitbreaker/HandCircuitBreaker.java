package io.github.tqha1011.herald_backend.circuitbreaker;

import io.github.tqha1011.herald_backend.notification.AttemptOutcome;
import io.github.tqha1011.herald_backend.provider.Outcome;
import lombok.RequiredArgsConstructor;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

@RequiredArgsConstructor
public class HandCircuitBreaker implements ProviderCircuitBreaker{

    private final CircuitBreakerProperties properties;
    private final Clock clock;
    private CircuitState state = CircuitState.CLOSED;
    private int probes;
    private int probesSucceeded = 0;
    private Instant openedAt;
    private final Deque<Boolean> window = new ArrayDeque<>();
    private int failedCount = 0;

    /**
     * HALF_OPEN as soon as the wait is over, whether or not anyone has asked: the standby is only asked
     * while the primary refuses, and would be reported OPEN for as long as the primary stays healthy.
     * Reading it changes nothing; the move itself is made by {@link #tryAcquirePermit()}.
     */
    @Override
    public synchronized CircuitState state() {
        if (state == CircuitState.OPEN && !clock.instant().isBefore(openedAt.plus(properties.waitDuration()))) {
            return CircuitState.HALF_OPEN;
        }
        return state;
    }

    @Override
    public synchronized boolean tryAcquirePermit() {
        Instant now = clock.instant();
        if(state == CircuitState.OPEN){
            if(now.isBefore(openedAt.plus(properties.waitDuration()))){
                return false;
            }
            state = CircuitState.HALF_OPEN;
            probes = 0;
            probesSucceeded = 0;
        }
        if (state == CircuitState.HALF_OPEN) {

            // Do not allow more than max probes in HALF_OPEN state
            if(probes >= properties.halfOpenProbes()){
                return false;
            }
            probes++;
        }
        return true;
    }

    @Override
    public synchronized void record(Outcome outcome) {
        boolean ok = outcome.status() == AttemptOutcome.OK;
        boolean error = outcome.status() == AttemptOutcome.ERROR || outcome.status() == AttemptOutcome.TIMEOUT;
        if(state == CircuitState.CLOSED && (ok || error)){
            window.addLast(ok);
            if(error) failedCount++;

            if(window.size() > properties.windowSize() && window.removeFirst() == false) failedCount--;

            if(window.size() >= properties.minimumCalls() &&
                    (double) failedCount / window.size() >= properties.failureRateThreshold()){
                open();
            }
        }

        else if(state == CircuitState.HALF_OPEN){
            if(error) open();
            else if(!ok) probes--;
            else if(++probesSucceeded >= properties.halfOpenProbes()){
                state = CircuitState.CLOSED;
                window.clear();
                failedCount = 0;
            }
        }
    }

    private void open() {
        state = CircuitState.OPEN;
        openedAt = clock.instant();
        window.clear();
        failedCount = 0;
    }
}
