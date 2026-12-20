package io.github.tqha1011.herald_backend.provider;

import io.github.tqha1011.herald_backend.notification.Channel;
import jakarta.annotation.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * What to send, not who sends it. {@code subject} is only used by email, so it may be null.
 */
public record SendRequest(
        UUID requestId,
        Channel channel,
        String recipient,
        @Nullable String subject,
        String body
) {
    public SendRequest {
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(recipient, "recipient");
        Objects.requireNonNull(body, "body");
    }

    public static SendRequest of(UUID requestId, Channel channel, String recipient, @Nullable String subject, String body) {
        return new SendRequest(requestId, channel, recipient, subject, body);
    }
}
