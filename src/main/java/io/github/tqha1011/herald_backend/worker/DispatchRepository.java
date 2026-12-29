package io.github.tqha1011.herald_backend.worker;

import io.github.tqha1011.herald_backend.outbox.OutboxEntry;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/**
 * What the worker needs besides the notification state changes.
 * Extends {@link Repository} (not JpaRepository) so only the methods declared here exist.
 */
public interface DispatchRepository extends Repository<OutboxEntry, Long> {

    /** The data needed to send one notification. Call after claiming it. */
    @Query("""
            select new io.github.tqha1011.herald_backend.worker.DispatchItem(
                n.id, n.publicId, n.channel, n.recipient, n.payload, n.attemptCount, n.replayedAtAttempt,
                n.expiresAt, n.createdAt)
            from Notification n
            where n.id = :id
            """)
    Optional<DispatchItem> findByNotificationId(@Param("id") Long notificationId);

    @Modifying
    @Query("""
           insert into OutboxEntry (notificationId, stream) values (:notificationId, :stream)""")
    void pushOutboxToDlq(Long notificationId, String stream);
}
