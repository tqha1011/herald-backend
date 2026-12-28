package io.github.tqha1011.herald_backend.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Priority;
import io.github.tqha1011.herald_backend.queue.StreamName;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;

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

	/** The OTP objective is "within 1 s", so that boundary has to be a bucket Prometheus can see. */
	@Test
	void dispatchLatencyHasAOneSecondBucket() {
		var prometheus = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
		new HeraldMetrics(prometheus).dispatched(StreamName.OTP, Duration.ofMillis(200));

		assertThat(prometheus.scrape())
				.contains("herald_dispatch_latency_seconds_bucket{priority=\"OTP\",le=\"1.0\"} 1");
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
