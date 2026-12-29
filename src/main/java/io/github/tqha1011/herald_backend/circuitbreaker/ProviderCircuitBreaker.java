package io.github.tqha1011.herald_backend.circuitbreaker;

import io.github.tqha1011.herald_backend.provider.Outcome;

public interface ProviderCircuitBreaker {
    boolean tryAcquirePermit();
    void record(Outcome outcome);
    CircuitState state();
}
