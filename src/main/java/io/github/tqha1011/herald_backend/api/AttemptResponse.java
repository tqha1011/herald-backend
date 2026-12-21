package io.github.tqha1011.herald_backend.api;

import java.time.Instant;

import io.github.tqha1011.herald_backend.notification.AttemptOutcome;
import io.github.tqha1011.herald_backend.notification.DeliveryAttempt;
import jakarta.annotation.Nullable;

public record AttemptResponse(
		int attemptNo,
		AttemptOutcome outcome,
		@Nullable Integer latencyMs,
		@Nullable String errorCode,
		Instant startedAt) {

	public static AttemptResponse from(DeliveryAttempt a) {
		return new AttemptResponse(a.getAttemptNo(), a.getOutcome(), a.getLatencyMs(), a.getErrorCode(),
				a.getStartedAt());
	}
}
