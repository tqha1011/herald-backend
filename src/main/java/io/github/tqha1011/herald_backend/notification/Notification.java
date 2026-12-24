package io.github.tqha1011.herald_backend.notification;

import java.time.Instant;
import java.util.UUID;

import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;
import org.hibernate.type.SqlTypes;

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

/**
 * Data holder only. State transitions are conditional UPDATE queries (see the worker),
 * not setters, so there is deliberately no @Setter here.
 */
@Entity
@Table(name = "notifications")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
public class Notification {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	/** The only id that leaves the service (API, SSE). Never expose {@link #id}. */
	@UuidGenerator(style = UuidGenerator.Style.VERSION_7)
	@Column(name = "public_id", nullable = false, updatable = false, unique = true)
	private UUID publicId;

	@Column(name = "client_id", nullable = false, updatable = false)
	private String clientId;

	@Column(name = "idempotency_key", nullable = false, updatable = false)
	private String idempotencyKey;

	@Column(name = "request_hash", nullable = false, updatable = false)
	private byte[] requestHash;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, updatable = false)
	private Channel channel;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, updatable = false)
	private Priority priority;

	@Column(nullable = false, updatable = false)
	private String recipient;

	@JdbcTypeCode(SqlTypes.JSON)
	@Column(nullable = false, updatable = false)
	private NotificationPayload payload;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false)
	@Builder.Default
	private NotificationStatus status = NotificationStatus.QUEUED;

	@Column(name = "attempt_count", nullable = false)
	private int attemptCount;

	/** {@link #attemptCount} at the last DLQ replay. The retry budget counts from here. */
	@Column(name = "replayed_at_attempt", nullable = false)
	private int replayedAtAttempt;

	@Column(name = "next_attempt_at")
	private Instant nextAttemptAt;

	@Column(name = "lease_until")
	private Instant leaseUntil;

	@Column(name = "expires_at", updatable = false)
	private Instant expiresAt;

	@Column(name = "last_provider")
	private String lastProvider;

	@Column(name = "last_error")
	private String lastError;

	@Column(name = "sent_at")
	private Instant sentAt;

	@CreationTimestamp
	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	// Bulk/native UPDATEs bypass this: they must set updated_at = now() themselves.
	@UpdateTimestamp
	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;
}
