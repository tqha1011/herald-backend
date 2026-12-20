package io.github.tqha1011.herald_backend.notification;

import jakarta.annotation.Nullable;

/**
 * Channel-specific content, stored as jsonb in {@code notifications.payload}. Herald never queries
 * it, it only hands it to the provider. {@code subject} is only used by email.
 */
public record NotificationPayload(String body, @Nullable String subject) {
}
