package io.github.tqha1011.herald_backend.provider;

import java.time.Instant;

import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import io.github.tqha1011.herald_backend.notification.Channel;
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
 * One integration: a provider's support for one channel. This is the unit that is routed to,
 * rate-limited, circuit-broken and failed over. Edited at runtime by
 * {@code PUT /sim/providers/{name}/channels/{channel}}, so it exposes {@link #tune} instead of setters.
 */
@Entity
@Table(name = "provider_channels")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder
public class ProviderChannel {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "provider_id", nullable = false, updatable = false)
	private Long providerId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, updatable = false)
	private Channel channel;

	@Column(nullable = false)
	@Builder.Default
	private boolean enabled = true;

	@Column(name = "latency_ms", nullable = false)
	@Builder.Default
	private int latencyMs = 50;

	/** Share of calls answered with ERROR, 0..1. */
	@Column(name = "error_rate", nullable = false)
	private double errorRate;

	/** Share of calls that never answer, 0..1. */
	@Column(name = "timeout_rate", nullable = false)
	private double timeoutRate;

	@Column(name = "rate_limit_per_sec", nullable = false)
	@Builder.Default
	private int rateLimitPerSec = 1000;

	@Column(nullable = false)
	private boolean dedupe;

	@CreationTimestamp
	@Column(name = "created_at", nullable = false, updatable = false)
	private Instant createdAt;

	@UpdateTimestamp
	@Column(name = "updated_at", nullable = false)
	private Instant updatedAt;

	/** Apply a runtime config change. Mirrors the DB CHECK constraints so bad input fails fast. */
	public void tune(int latencyMs, double errorRate, double timeoutRate, int rateLimitPerSec, boolean dedupe) {
		if (latencyMs < 0) {
			throw new IllegalArgumentException("latencyMs must be >= 0");
		}
		if (errorRate < 0 || errorRate > 1) {
			throw new IllegalArgumentException("errorRate must be within 0..1");
		}
		if (timeoutRate < 0 || timeoutRate > 1) {
			throw new IllegalArgumentException("timeoutRate must be within 0..1");
		}
		if (rateLimitPerSec <= 0) {
			throw new IllegalArgumentException("rateLimitPerSec must be > 0");
		}
		this.latencyMs = latencyMs;
		this.errorRate = errorRate;
		this.timeoutRate = timeoutRate;
		this.rateLimitPerSec = rateLimitPerSec;
		this.dedupe = dedupe;
	}
}
