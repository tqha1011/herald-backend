package io.github.tqha1011.herald_backend.provider;

import jakarta.annotation.Nullable;

public record Outcome(
        OutcomeStatus status,
        int latencyMs,
        @Nullable String errorMessage,
        @Nullable String errorCode
) {
}
