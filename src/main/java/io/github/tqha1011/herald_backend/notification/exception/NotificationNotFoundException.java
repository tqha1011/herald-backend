package io.github.tqha1011.herald_backend.notification.exception;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** No notification with this public id. */
@ResponseStatus(HttpStatus.NOT_FOUND)
public class NotificationNotFoundException extends RuntimeException {

	public NotificationNotFoundException(UUID publicId) {
		super("Notification " + publicId + " not found");
	}
}
