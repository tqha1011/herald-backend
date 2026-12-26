package io.github.tqha1011.herald_backend.notification.exception;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** Only a DEAD notification whose deadline has not passed can be replayed. */
@ResponseStatus(HttpStatus.CONFLICT)
public class NotReplayableException extends RuntimeException {

	public NotReplayableException(UUID publicId) {
		super("Notification " + publicId + " is not dead or has expired");
	}
}
