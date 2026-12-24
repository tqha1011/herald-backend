package io.github.tqha1011.herald_backend.api;

import java.time.Instant;
import java.util.UUID;

import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Notification;
import io.github.tqha1011.herald_backend.notification.Priority;

/** One entry of the DLQ listing. {@code id} is the public id. */
public record DeadNotificationResponse(UUID id, Channel channel, Priority priority, String lastError,
		int attemptCount, Instant expiresAt, Instant diedAt) {

	static DeadNotificationResponse from(Notification n) {
		return new DeadNotificationResponse(n.getPublicId(), n.getChannel(), n.getPriority(), n.getLastError(),
				n.getAttemptCount(), n.getExpiresAt(), n.getUpdatedAt());
	}
}
