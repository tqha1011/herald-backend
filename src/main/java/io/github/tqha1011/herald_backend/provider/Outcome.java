package io.github.tqha1011.herald_backend.provider;

import io.github.tqha1011.herald_backend.notification.AttemptOutcome;

import jakarta.annotation.Nullable;

public record Outcome(
        AttemptOutcome status,
        int latencyMs,
        @Nullable String errorMessage,
        @Nullable String errorCode
) {
}
