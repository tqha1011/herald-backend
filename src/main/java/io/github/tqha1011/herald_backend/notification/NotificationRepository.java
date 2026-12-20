package io.github.tqha1011.herald_backend.notification;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * State transitions are conditional bulk UPDATEs: the number of rows updated says whether this
 * worker still owns the notification (0 = someone else does, stop). Bulk updates bypass
 * {@code @UpdateTimestamp}, so every one of them sets {@code updatedAt} itself.
 *
 * <p>The finishing transitions are fenced by {@code attemptNo}: they only apply while the row is
 * still on the attempt this worker claimed, so a slow worker can never overwrite a newer attempt.
 */
public interface NotificationRepository extends JpaRepository<Notification, Long> {

    Optional<Notification> findByPublicId(UUID publicId);

    Optional<Notification> findByClientIdAndIdempotencyKey(String clientId, String idempotencyKey);

    /**
     * QUEUED / RETRY_WAIT to SENDING: takes the lease and starts a new attempt. The attempt number of
     * the call is the new {@code attemptCount}.
     */
    @Modifying
    @Query("""
            update Notification n
            set n.status = NotificationStatus.SENDING, n.leaseUntil = :leaseUntil,
                n.attemptCount = n.attemptCount + 1, n.updatedAt = :now
            where n.id = :id and n.status in (NotificationStatus.QUEUED, NotificationStatus.RETRY_WAIT)""")
    int claimForSending(@Param("id") Long id, @Param("now") Instant now, @Param("leaseUntil") Instant leaseUntil);

    @Modifying
    @Query("""
            update Notification n
            set n.status = NotificationStatus.SENT, n.sentAt = :now, n.leaseUntil = null,
                n.lastProvider = :provider, n.lastError = null, n.updatedAt = :now
            where n.id = :id and n.status = NotificationStatus.SENDING and n.attemptCount = :attemptNo""")
    int markSent(@Param("id") Long id, @Param("attemptNo") int attemptNo, @Param("now") Instant now,
                 @Param("provider") String provider);

    @Modifying
    @Query("""
            update Notification n
            set n.status = NotificationStatus.RETRY_WAIT, n.nextAttemptAt = :nextAttemptAt, n.leaseUntil = null,
                n.lastProvider = :provider, n.lastError = :error, n.updatedAt = :now
            where n.id = :id and n.status = NotificationStatus.SENDING and n.attemptCount = :attemptNo""")
    int markRetryWait(@Param("id") Long id, @Param("attemptNo") int attemptNo, @Param("now") Instant now,
                      @Param("nextAttemptAt") Instant nextAttemptAt, @Param("error") String error,
                      @Param("provider") String provider);

    @Modifying
    @Query("""
            update Notification n
            set n.status = NotificationStatus.DEAD, n.leaseUntil = null,
                n.lastProvider = :provider, n.lastError = :error, n.updatedAt = :now
            where n.id = :id and n.status = NotificationStatus.SENDING and n.attemptCount = :attemptNo""")
    int markDead(@Param("id") Long id, @Param("attemptNo") int attemptNo, @Param("now") Instant now,
                 @Param("error") String error, @Param("provider") String provider);

    @Modifying
    @Query("""
            update Notification n
            set n.status = NotificationStatus.EXPIRED, n.leaseUntil = null, n.updatedAt = :now
            where n.id = :id and n.status = NotificationStatus.SENDING and n.attemptCount = :attemptNo""")
    int markExpired(@Param("id") Long id, @Param("attemptNo") int attemptNo, @Param("now") Instant now);
}
