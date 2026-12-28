package io.github.tqha1011.herald_backend.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.NewNotification;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;
import io.github.tqha1011.herald_backend.notification.NotificationService;
import io.github.tqha1011.herald_backend.notification.Priority;
import io.micrometer.core.instrument.MeterRegistry;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class AcceptedMetricTest {

	@Autowired
	NotificationService service;

	@Autowired
	MeterRegistry registry;

	@Test
	void aRepeatedRequestIsCountedOnce() {
		var request = new NewNotification("metrics-" + UUID.randomUUID(), "once", Channel.SMS, Priority.TXN,
				"+84901234567", new NotificationPayload("hello", null), null);
		double before = accepted();

		service.create(request);
		service.create(request);

		assertThat(accepted()).isEqualTo(before + 1);
	}

	private double accepted() {
		return registry.get("herald.notifications.accepted")
				.tags("priority", "TXN", "channel", "SMS").counter().count();
	}
}
