package io.github.tqha1011.herald_backend.notification;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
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

    List<Notification> findByStatusOrderByUpdatedAtDescIdDesc(NotificationStatus status, Pageable page);

    interface CurrentCounts {
        long getSending();
        long getRetryWait();
        long getDead();
    }
    /**
     * DEAD to QUEUED with a fresh retry budget. 0 means it is not dead (any more), or its deadline has
     * passed and sending it would be worse than not.
     */
    @Modifying
    @Query("""
            update Notification n
            set n.status = NotificationStatus.QUEUED, n.replayedAtAttempt = n.attemptCount, n.updatedAt = :now
            where n.id = :id and n.status = NotificationStatus.DEAD
              and (n.expiresAt is null or n.expiresAt > :now)""")
    int replayDead(@Param("id") Long id, @Param("now") Instant now);

    /**
     * QUEUED / RETRY_WAIT to SENDING: takes the lease and starts a new attempt. The attempt number of
     * the call is the new {@code attemptCount}.
     */
    @Modifying
    @Query("""
            update Notification n
            set n.status = NotificationStatus.SENDING, n.leaseUntil = :leaseUntil,
                n.attemptCount = n.attemptCount + 1, n.updatedAt = :now
            where n.id = :id and (n.status in (NotificationStatus.QUEUED, NotificationStatus.RETRY_WAIT)
                        or (n.status = NotificationStatus.SENDING and n.leaseUntil < :now))""")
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

    /**
     * SENDING to RETRY_WAIT when no provider could be called. {@code replayedAtAttempt} moves up with the
     * attempt number, so this round is left out of the retry budget while the number still fences.
     */
    @Modifying
    @Query("""
            update Notification n
            set n.status = NotificationStatus.RETRY_WAIT, n.nextAttemptAt = :nextAttemptAt, n.leaseUntil = null,
                n.replayedAtAttempt = n.replayedAtAttempt + 1, n.lastError = :error, n.updatedAt = :now
            where n.id = :id and n.status = NotificationStatus.SENDING and n.attemptCount = :attemptNo""")
    int markBlocked(@Param("id") Long id, @Param("attemptNo") int attemptNo, @Param("now") Instant now,
                    @Param("nextAttemptAt") Instant nextAttemptAt, @Param("error") String error);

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


    @Query(value = """
                select (select count(*) from notifications where status = 'SENDING')    as sending,
                       (select count(*) from notifications where status = 'RETRY_WAIT') as "retryWait",
                       (select count(*) from notifications where status = 'DEAD')       as dead
                """, nativeQuery = true)
    CurrentCounts countCurrent();
}
