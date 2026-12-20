package io.github.tqha1011.herald_backend.notification;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import jakarta.annotation.Nullable;

public interface DeliveryAttemptRepository extends JpaRepository<DeliveryAttempt, Long> {

	List<DeliveryAttempt> findByNotificationIdOrderByAttemptNoAsc(Long notificationId);

	/**
	 * Appends one attempt row. Attempts are append-only, so this is the only way the worker writes them.
	 * Takes {@link AttemptOutcome} (not the provider package's enum) to keep {@code notification}
	 * independent of {@code provider}; the caller maps between the two.
	 *
	 * @param latencyMs time the provider call took, null if it never ran
	 * @param errorCode provider or simulator error code, null on success
	 */
	default DeliveryAttempt create(Long notificationId, int attemptNo, Long providerChannelId,
			AttemptOutcome outcome, @Nullable Integer latencyMs, @Nullable String errorCode) {
		return save(DeliveryAttempt.builder()
				.notificationId(notificationId)
				.attemptNo(attemptNo)
				.providerChannelId(providerChannelId)
				.outcome(outcome)
				.latencyMs(latencyMs)
				.errorCode(errorCode)
				.build());
	}
}
