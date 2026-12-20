package io.github.tqha1011.herald_backend.notification;

import jakarta.annotation.Nullable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * A request to create a notification, as the service sees it (independent of the HTTP layer).
 * {@code idempotencyKey} identifies the request; everything else is what the key must stay bound to.
 */
public record NewNotification(
		String clientId,
		String idempotencyKey,
		Channel channel,
		Priority priority,
		String recipient,
		NotificationPayload payload,
		@Nullable Integer expiresInSeconds) {

	/** sha-256 of everything except the key: same key + same hash = same request. */
	public byte[] requestHash() {
		String canonical = String.join("\u0000",
				channel.name(),
				priority.name(),
				recipient,
				payload.subject() == null ? "-" : "+" + payload.subject(),
				payload.body(),
				String.valueOf(expiresInSeconds));
		try {
			return MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException("SHA-256 is always available", e);
		}
	}
}
