package io.github.tqha1011.herald_backend.notification;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

	Optional<Notification> findByPublicId(UUID publicId);

	Optional<Notification> findByClientIdAndIdempotencyKey(String clientId, String idempotencyKey);
}
