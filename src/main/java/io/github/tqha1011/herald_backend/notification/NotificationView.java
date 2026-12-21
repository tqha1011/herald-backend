package io.github.tqha1011.herald_backend.notification;

import java.util.List;

/** A notification together with its provider calls, oldest first. */
public record NotificationView(Notification notification, List<DeliveryAttempt> attempts) {
}
