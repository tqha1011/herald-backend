package io.github.tqha1011.herald_backend.realtime;

import io.github.tqha1011.herald_backend.queue.StreamName;

import java.time.Instant;
import java.util.UUID;

public record NotificationEvent(UUID id, StreamName stream, Stage stage,
                                String provider, Integer attempt, String detail, Instant at) {

    public enum Stage { ACCEPTED, SENDING, PROVIDER_RESULT, BLOCKED, STATE_CHANGED }

    public static NotificationEvent of(UUID id, StreamName stream, Stage stage, String provider, Integer attempt, String detail) {
        return new NotificationEvent(id, stream, stage, provider, attempt, detail, Instant.now());
    }
}
