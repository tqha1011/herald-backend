package io.github.tqha1011.herald_backend.worker;

import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;

import java.time.Instant;
import java.util.UUID;

public record DispatchItem(Long outboxId,
                           Long notificationId,
                           UUID publicId,
                           Channel channel,
                           String recipient,
                           NotificationPayload payload,
                           int attemptCount,
                           Instant expiresAt) {
    public static DispatchItem of(Long outboxId, Long notificationId, UUID publicId, Channel channel, String recipient, NotificationPayload payload, Instant expiresAt) {
        return new DispatchItem(outboxId, notificationId, publicId, channel, recipient, payload, 0, expiresAt);
    }

    public String body() {
        return payload.body();
    }

    public String subject() {
        return payload.subject();
    }
}
