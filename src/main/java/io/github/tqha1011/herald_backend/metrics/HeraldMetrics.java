package io.github.tqha1011.herald_backend.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class HeraldMetrics {
    private final MeterRegistry meterRegistry;
}
