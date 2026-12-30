package io.github.tqha1011.herald_backend.metrics;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.stream.Stream;

import io.github.tqha1011.herald_backend.notification.NotificationStatus;
import org.springframework.stereotype.Component;

import io.github.tqha1011.herald_backend.circuitbreaker.CircuitState;
import io.github.tqha1011.herald_backend.notification.AttemptOutcome;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Priority;
import io.github.tqha1011.herald_backend.queue.StreamName;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;

/**
 * Herald's own metrics, so names and labels are spelled in one place. Labels only take values from small
 * fixed sets, never ids or error texts. The {@code priority} label is given as the lane where the caller
 * is the worker.
 */
@Component
@RequiredArgsConstructor
public class HeraldMetrics {

	public enum DeadReason { REJECTED, RETRIES_EXHAUSTED }

	/** The providers that V1 seeds, only used to register their series up front. */
	private static final List<String> PROVIDERS = List.of("primary", "secondary");

	/** The DLQ stream has no worker, so it is not a priority. */
	private static final List<StreamName> LANES =
			List.of(StreamName.OTP, StreamName.TXN, StreamName.MARKETING);

	/** 1 s has to stay one of them: the OTP objective is measured against it. */
	private static final Duration[] LATENCY_BUCKETS = Stream
			.of(100, 250, 500, 1_000, 2_500, 5_000, 10_000, 30_000, 60_000, 300_000)
			.map(Duration::ofMillis)
			.toArray(Duration[]::new);

	private final MeterRegistry meterRegistry;

	/** A series has to exist before its first event, otherwise {@code increase()} misses that one. */
	@PostConstruct
	void registerAtZero() {
		for (Priority priority : Priority.values()) {
			for (Channel channel : Channel.values()) {
				acceptedCounter(priority, channel);
			}
		}
		for (String provider : PROVIDERS) {
			for (Channel channel : Channel.values()) {
				for (AttemptOutcome outcome : AttemptOutcome.values()) {
					attemptCounter(provider, channel, outcome);
				}
			}
			LANES.forEach(lane -> rateLimitedCounter(provider, lane));
		}
		for (StreamName lane : LANES) {
			retryCounter(lane);
			expiredCounter(lane);
			dispatchTimer(lane);
			for (DeadReason reason : DeadReason.values()) {
				deadCounter(lane, reason);
			}
		}
	}

	/** A new notification was stored. A repeated request is not one. */
	public void accepted(Priority priority, Channel channel) {
		acceptedCounter(priority, channel).increment();
	}

	/** A provider was called. */
	public void providerAttempt(String provider, Channel channel, AttemptOutcome outcome) {
		attemptCounter(provider, channel, outcome).increment();
	}

	/** Our own token bucket refused the call, so the provider was not called. */
	public void rateLimited(String provider, StreamName lane) {
		rateLimitedCounter(provider, lane).increment();
	}

	/** A provider call failed and the notification waits for another one. */
	public void retried(StreamName lane) {
		retryCounter(lane).increment();
	}

	public void died(StreamName lane, DeadReason reason) {
		deadCounter(lane, reason).increment();
	}

	public void expired(StreamName lane) {
		expiredCounter(lane).increment();
	}

	/** Time from {@code created_at} to {@code SENT}. */
	public void dispatched(StreamName lane, Duration latency) {
		dispatchTimer(lane).record(latency);
	}

	/** Registers the gauge for the oldest message stuck in queue */
	public void outboxLag(StreamName streamName, Supplier<Number> seconds){
		Gauge.builder("herald.outbox.lag.seconds", seconds)
				.tag("stream", streamName.name())
				.register(meterRegistry);
	}

	public void queueDepth(StreamName streamName, Supplier<Number> depth){
		Gauge.builder("herald.queue.depth", depth)
				.tag("stream", streamName.name())
				.register(meterRegistry);
	}

	/** Registers the gauge of one breaker. {@code state} is read at every scrape. */
	public void circuitState(String provider, Channel channel, Supplier<CircuitState> state) {
		Gauge.builder("herald.provider.circuit.state", () -> code(state.get()))
				.tag("provider", provider)
				.tag("channel", channel.name())
				.register(meterRegistry);
	}

	public void notificationStatus(NotificationStatus status, Supplier<Number> count){
		Gauge.builder("herald.notifications.status", count)
				.tag("status", status.name())
				.register(meterRegistry);
	}

	public void inflight(StreamName lane, Supplier<Number> count) {
		Gauge.builder("herald.worker.inflight", count)
				.tag("priority", lane.name())
				.register(meterRegistry);
	}

	/** Spelled out: the order of the enum is not the order from healthy to broken. */
	private static int code(CircuitState state) {
		return switch (state) {
			case CLOSED -> 0;
			case HALF_OPEN -> 1;
			case OPEN -> 2;
		};
	}

	// Each of these returns the registered meter when there already is one.

	private Counter acceptedCounter(Priority priority, Channel channel) {
		return meterRegistry.counter("herald.notifications.accepted",
				"priority", priority.name(), "channel", channel.name());
	}

	private Counter attemptCounter(String provider, Channel channel, AttemptOutcome outcome) {
		return meterRegistry.counter("herald.provider.attempts",
				"provider", provider, "channel", channel.name(), "outcome", outcome.name());
	}

	private Counter rateLimitedCounter(String provider, StreamName lane) {
		return meterRegistry.counter("herald.ratelimit.denied", "provider", provider, "priority", lane.name());
	}

	private Counter retryCounter(StreamName lane) {
		return meterRegistry.counter("herald.retries", "priority", lane.name());
	}

	private Counter deadCounter(StreamName lane, DeadReason reason) {
		return meterRegistry.counter("herald.dlq",
				"reason", reason.name().toLowerCase(Locale.ROOT), "priority", lane.name());
	}

	private Counter expiredCounter(StreamName lane) {
		return meterRegistry.counter("herald.expired", "priority", lane.name());
	}

	private Timer dispatchTimer(StreamName lane) {
		return Timer.builder("herald.dispatch.latency")
				.tag("priority", lane.name())
				.serviceLevelObjectives(LATENCY_BUCKETS)
				.register(meterRegistry);
	}
}
