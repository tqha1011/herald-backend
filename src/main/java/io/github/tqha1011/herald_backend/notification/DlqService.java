package io.github.tqha1011.herald_backend.notification;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.tqha1011.herald_backend.notification.exception.NotReplayableException;
import io.github.tqha1011.herald_backend.notification.exception.NotificationNotFoundException;
import io.github.tqha1011.herald_backend.outbox.OutboxEntry;
import io.github.tqha1011.herald_backend.outbox.OutboxRepository;
import io.github.tqha1011.herald_backend.queue.StreamName;
import lombok.RequiredArgsConstructor;

/** Dead notifications are read from Postgres; the notif:dlq stream only carries their ids. */
@Service
@RequiredArgsConstructor
public class DlqService {

	private final NotificationRepository notifications;
	private final OutboxRepository outbox;
	private final TransactionTemplate tx;

	/** Newest first. */
	public List<Notification> list(int page, int size) {
		return notifications.findByStatusOrderByUpdatedAtDescIdDesc(NotificationStatus.DEAD, PageRequest.of(page, size));
	}

	/**
	 * Puts a dead notification back on the stream of its priority, state change and outbox row in one
	 * transaction.
	 *
	 * @throws NotificationNotFoundException unknown public id
	 * @throws NotReplayableException not dead, or expired
	 */
	public void replay(UUID publicId) {
		Notification notification = notifications.findByPublicId(publicId)
				.orElseThrow(() -> new NotificationNotFoundException(publicId));
		tx.executeWithoutResult(status -> {
			if (notifications.replayDead(notification.getId(), Instant.now()) == 0) {
				throw new NotReplayableException(publicId);
			}
			outbox.save(OutboxEntry.builder()
					.notificationId(notification.getId())
					.stream(StreamName.of(notification.getPriority()).key())
					.build());
		});
	}
}
