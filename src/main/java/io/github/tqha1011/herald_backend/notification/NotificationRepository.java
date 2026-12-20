package io.github.tqha1011.herald_backend.notification;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    Optional<Notification> findByPublicId(UUID publicId);

    Optional<Notification> findByClientIdAndIdempotencyKey(String clientId, String idempotencyKey);


    @Modifying
    @Query("""
            update Notification n
            			set n.sentAt = :now, n.leaseUntil = :leaseUntil
            			where n.id in :notificationIds and n.expiresAt is null""")
    void markNotificationSent(@Param("notificationIds") List<Long> notificationIds, @Param("now") Instant now,
                              @Param("leaseUntil") Instant leaseUntil);
}
