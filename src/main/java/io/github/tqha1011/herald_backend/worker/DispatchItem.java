package io.github.tqha1011.herald_backend.worker;

import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;

import java.time.Instant;
import java.util.UUID;

public record DispatchItem(Long notificationId,
                           UUID publicId,
                           Channel channel,
                           String recipient,
                           NotificationPayload payload,
                           int attemptCount,
                           int replayedAtAttempt,
                           Instant expiresAt,
                           Instant createdAt) {
    public String body() {
        return payload.body();
    }

    public String subject() {
        return payload.subject();
    }
}
