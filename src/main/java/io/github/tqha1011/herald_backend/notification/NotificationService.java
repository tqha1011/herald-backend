package io.github.tqha1011.herald_backend.notification;

import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.tqha1011.herald_backend.notification.exception.IdempotencyConflictException;
import io.github.tqha1011.herald_backend.notification.exception.NotificationNotFoundException;
import io.github.tqha1011.herald_backend.outbox.OutboxEntry;
import io.github.tqha1011.herald_backend.outbox.OutboxRepository;
import io.github.tqha1011.herald_backend.queue.StreamName;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class NotificationService {

	private static final int DEFAULT_OTP_EXPIRY_SECONDS = 120;

	private final NotificationRepository notifications;
	private final OutboxRepository outbox;
	private final DeliveryAttemptRepository attempts;
	private final TransactionTemplate tx;

	/**
	 * Creates the notification and its outbox row in one transaction, or returns the original when
	 * the same (client, key, request) was already accepted.
	 *
	 * @throws IdempotencyConflictException same key, different request
	 */
	public Notification create(NewNotification request) {
		byte[] hash = request.requestHash();

		var existing = notifications.findByClientIdAndIdempotencyKey(request.clientId(), request.idempotencyKey());
		if (existing.isPresent()) {
			return replay(existing.get(), hash);
		}

		try {
			// Not @Transactional on this method: the unique-constraint failure must surface after the
			// insert transaction rolled back, so the re-read below runs in a clean one.
			return tx.execute(status -> insert(request, hash));
		}
		catch (DataIntegrityViolationException e) {
			// Lost a race with a concurrent request using the same key: return the winner's row.
			return notifications.findByClientIdAndIdempotencyKey(request.clientId(), request.idempotencyKey())
					.map(winner -> replay(winner, hash))
					.orElseThrow(() -> e);
		}
	}

	/**
	 * One query for the notification, one for all its attempts (not one per attempt).
	 *
	 * @throws NotificationNotFoundException unknown public id
	 */
	public NotificationView view(UUID publicId) {
		Notification notification = notifications.findByPublicId(publicId)
				.orElseThrow(() -> new NotificationNotFoundException(publicId));
		return new NotificationView(notification,
				attempts.findByNotificationIdOrderByAttemptNoAsc(notification.getId()));
	}

	private Notification insert(NewNotification request, byte[] hash) {
		Notification saved = notifications.saveAndFlush(Notification.builder()
				.clientId(request.clientId())
				.idempotencyKey(request.idempotencyKey())
				.requestHash(hash)
				.channel(request.channel())
				.priority(request.priority())
				.recipient(request.recipient())
				.payload(request.payload())
				.expiresAt(expiresAt(request))
				.build());
		outbox.save(OutboxEntry.builder()
				.notificationId(saved.getId())
				.stream(StreamName.of(request.priority()).key())
				.build());
		return saved;
	}

	private Notification replay(Notification original, byte[] hash) {
		if (!Arrays.equals(original.getRequestHash(), hash)) {
			throw new IdempotencyConflictException();
		}
		return original;
	}

	/** An OTP is useless after ~2 minutes, so it always gets a deadline; other priorities only if asked. */
	private Instant expiresAt(NewNotification request) {
		Integer seconds = request.expiresInSeconds();
		if (seconds == null && request.priority() == Priority.OTP) {
			seconds = DEFAULT_OTP_EXPIRY_SECONDS;
		}
		return seconds == null ? null : Instant.now().plusSeconds(seconds);
	}
}
