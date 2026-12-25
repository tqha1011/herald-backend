package io.github.tqha1011.herald_backend.worker;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.tqha1011.herald_backend.queue.StreamName;

class RetryPropertiesTest {

	@Test
	void refusesAConfigWithAStreamMissing() {
		var policy = new RetryProperties.Policy(3, Duration.ofSeconds(1), RetryProperties.Backoff.FLAT);

		assertThatThrownBy(() -> new RetryProperties(Map.of(StreamName.OTP, policy, StreamName.TXN, policy)))
				.hasMessageContaining("MARKETING");
	}
}
