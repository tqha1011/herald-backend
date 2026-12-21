package io.github.tqha1011.herald_backend.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Notification;
import io.github.tqha1011.herald_backend.notification.NotificationStatus;
import io.github.tqha1011.herald_backend.notification.NotificationView;
import io.github.tqha1011.herald_backend.notification.Priority;
import jakarta.annotation.Nullable;

/**
 * Current state plus the attempts. {@code id} is the public id. Recipient and payload are left out on
 * purpose: this endpoint answers "what happened to it", not "what did it say".
 */
public record NotificationDetailResponse(
		UUID id,
		Channel channel,
		Priority priority,
		NotificationStatus status,
		int attemptCount,
		@Nullable String lastProvider,
		@Nullable String lastError,
		Instant createdAt,
		@Nullable Instant sentAt,
		@Nullable Instant expiresAt,
		List<AttemptResponse> attempts) {

	public static NotificationDetailResponse from(NotificationView view) {
		Notification n = view.notification();
		return new NotificationDetailResponse(
				n.getPublicId(), n.getChannel(), n.getPriority(), n.getStatus(), n.getAttemptCount(),
				n.getLastProvider(), n.getLastError(), n.getCreatedAt(), n.getSentAt(), n.getExpiresAt(),
				view.attempts().stream().map(AttemptResponse::from).toList());
	}
}
