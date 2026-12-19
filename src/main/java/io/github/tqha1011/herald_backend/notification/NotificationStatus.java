package io.github.tqha1011.herald_backend.notification;

/**
 * See docs/specs/01-architecture.md section 5. Terminal states: SENT, EXPIRED, DEAD.
 */
public enum NotificationStatus {
	QUEUED, SENDING, SENT, RETRY_WAIT, EXPIRED, DEAD;

	public boolean isTerminal() {
		return this == SENT || this == EXPIRED || this == DEAD;
	}
}
