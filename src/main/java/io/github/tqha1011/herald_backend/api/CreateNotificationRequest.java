package io.github.tqha1011.herald_backend.api;

import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Priority;
import jakarta.annotation.Nullable;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record CreateNotificationRequest(
		@NotNull Channel channel,
		@NotNull Priority priority,
		@NotBlank String recipient,
		@NotBlank String body,
		@Nullable String subject,
		@Nullable @Positive Integer expiresInSeconds) {
}
