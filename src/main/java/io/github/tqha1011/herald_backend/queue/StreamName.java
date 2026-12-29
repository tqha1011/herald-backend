package io.github.tqha1011.herald_backend.queue;

import io.github.tqha1011.herald_backend.notification.Priority;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.experimental.Accessors;

/** The Redis stream of each priority lane. The single place where stream names are spelled. */
@RequiredArgsConstructor
@Getter
@Accessors(fluent = true)
public enum StreamName {
	OTP("notif:otp"),
	TXN("notif:txn"),
	MARKETING("notif:marketing"),
	DLQ("notif:dlq");

	/** The consumer group the workers read every stream through. */
	public static final String GROUP = "workers";

	private final String key;

	public static StreamName of(Priority priority) {
		return switch (priority) {
			case OTP -> OTP;
			case TXN -> TXN;
			case MARKETING -> MARKETING;
		};
	}
}
