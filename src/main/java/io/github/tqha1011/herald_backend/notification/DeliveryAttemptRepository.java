package io.github.tqha1011.herald_backend.notification;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DeliveryAttemptRepository extends JpaRepository<DeliveryAttempt, Long> {

	List<DeliveryAttempt> findByNotificationIdOrderByAttemptNoAsc(Long notificationId);
}
