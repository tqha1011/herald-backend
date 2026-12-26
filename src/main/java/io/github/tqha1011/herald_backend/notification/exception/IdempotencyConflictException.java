package io.github.tqha1011.herald_backend.notification.exception;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

/** Same Idempotency-Key reused with a different request. Never silently accepted. */
@ResponseStatus(HttpStatus.CONFLICT)
public class IdempotencyConflictException extends RuntimeException {

	public IdempotencyConflictException() {
		super("Idempotency-Key was already used with a different request");
	}
}
