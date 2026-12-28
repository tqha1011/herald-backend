package io.github.tqha1011.herald_backend.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Priority;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;

/** No Spring: the class only needs a registry. So {@code registerAtZero} is called by hand here. */
class HeraldMetricsTest {

	SimpleMeterRegistry registry = new SimpleMeterRegistry();
	HeraldMetrics metrics = new HeraldMetrics(registry);

	@Test
	void everyAcceptedCounterStartsAtZero() {
		metrics.registerAtZero();

		assertThat(registry.find("herald.notifications.accepted").counters())
				.hasSize(9) // 3 priorities x 3 channels
				.allSatisfy(counter -> assertThat(counter.count()).isZero());
	}

	@Test
	void countsByPriorityAndChannel() {
		metrics.accepted(Priority.OTP, Channel.SMS);

		assertThat(registry.get("herald.notifications.accepted")
				.tags("priority", "OTP", "channel", "SMS").counter().count()).isEqualTo(1);
		assertThat(registry.find("herald.notifications.accepted")
				.tags("priority", "TXN", "channel", "SMS").counter()).isNull();
	}
}
