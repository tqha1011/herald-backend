package io.github.tqha1011.herald_backend.metrics;

import org.springframework.stereotype.Component;

import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Priority;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;

/**
 * Herald's own metrics, so names and labels are spelled in one place. Labels only take values from small
 * fixed sets, never ids or error texts.
 */
@Component
@RequiredArgsConstructor
public class HeraldMetrics {

	private final MeterRegistry meterRegistry;

	/** A series has to exist before its first event, otherwise {@code increase()} misses that one. */
	@PostConstruct
	void registerAtZero() {
		for (Priority priority : Priority.values()) {
			for (Channel channel : Channel.values()) {
				acceptedCounter(priority, channel);
			}
		}
	}

	/** A new notification was stored. A repeated request is not one. */
	public void accepted(Priority priority, Channel channel) {
		acceptedCounter(priority, channel).increment();
	}

	/** Returns the registered counter when there already is one. */
	private Counter acceptedCounter(Priority priority, Channel channel) {
		return meterRegistry.counter("herald.notifications.accepted",
				"priority", priority.name(), "channel", channel.name());
	}
}
