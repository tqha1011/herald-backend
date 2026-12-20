package io.github.tqha1011.herald_backend.provider;

import io.github.tqha1011.herald_backend.notification.Channel;

import java.util.UUID;

public record SendRequest(
        UUID requestId,
        Channel channel,
        String recipient,
        String subject,
        String body
) {
    public static SendRequest of(UUID requestId, Channel channel, String recipient, String subject, String body) {
        return new SendRequest(requestId, channel, recipient, subject, body);
    }
}
