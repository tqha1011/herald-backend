package io.github.tqha1011.herald_backend.api;

import java.util.UUID;

import io.github.tqha1011.herald_backend.notification.NotificationStatus;

/** {@code id} is the notification's public id, never the internal one. */
public record NotificationResponse(UUID id, NotificationStatus status) {
}
