package io.github.tqha1011.herald_backend.notification;

import java.time.Instant;

import org.hibernate.annotations.CreationTimestamp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** Append-only record of one provider call. */
@Entity
@Table(name = "delivery_attempts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
public class DeliveryAttempt {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	// Plain id, not @ManyToOne: the worker never needs the whole Notification to log an attempt.
	@Column(name = "notification_id", nullable = false, updatable = false)
	private Long notificationId;

	@Column(name = "attempt_no", nullable = false, updatable = false)
	private int attemptNo;

	// Plain id, like notificationId. Identifies the (provider, channel) integration that was called.
	@Column(name = "provider_channel_id", nullable = false, updatable = false)
	private Long providerChannelId;


	@Enumerated(EnumType.STRING)
	@Column(nullable = false, updatable = false)
	private AttemptOutcome outcome;

	@Column(name = "latency_ms", updatable = false)
	private Integer latencyMs;

	@Column(name = "error_code", updatable = false)
	private String errorCode;

	@CreationTimestamp
	@Column(name = "started_at", nullable = false, updatable = false)
	private Instant startedAt;
}
