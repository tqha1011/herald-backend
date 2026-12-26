package io.github.tqha1011.herald_backend.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import io.github.tqha1011.herald_backend.provider.http.ProviderHttpConfig;
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient;
import io.github.tqha1011.herald_backend.provider.sim.SimSecondaryConfig;

/** Which client the worker gets, and that a second one exists, in both provider modes. */
class ProviderWiringTest {

	private final ApplicationContextRunner runner = new ApplicationContextRunner()
			.withBean(ProviderProperties.class,
					() -> new ProviderProperties(0, BigDecimal.ZERO, 60_000, "http://localhost", 1000, 1000))
			.withUserConfiguration(SimProviderClient.class, ProviderHttpConfig.class, SimSecondaryConfig.class);

	@ParameterizedTest
	@ValueSource(strings = { "http", "in-memory" })
	void primaryIsTheDefaultAndSecondaryIsThereByName(String mode) {
		runner.withPropertyValues("herald.provider.mode=" + mode).run(context -> {
			assertThat(context.getBean(ProviderClient.class).name()).isEqualTo("primary");
			assertThat(context.getBean("secondaryProvider", ProviderClient.class).name()).isEqualTo("secondary");
		});
	}
}
