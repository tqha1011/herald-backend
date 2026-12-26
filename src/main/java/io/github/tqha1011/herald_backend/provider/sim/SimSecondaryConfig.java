package io.github.tqha1011.herald_backend.provider.sim;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Fallback;

import io.github.tqha1011.herald_backend.provider.Outcome;
import io.github.tqha1011.herald_backend.provider.ProviderClient;
import io.github.tqha1011.herald_backend.provider.SendRequest;

/** The second provider when the simulator is called in memory. {@link SimProviderClient} is the first. */
@Configuration
@ConditionalOnProperty(name = "herald.provider.mode", havingValue = "in-memory")
public class SimSecondaryConfig {

	@Bean
	@Fallback
	ProviderClient secondaryProvider(SimProviderClient sim) {
		return new ProviderClient() {
			@Override
			public String name() {
				return "secondary";
			}

			@Override
			public Outcome sendRequest(SendRequest request) {
				return sim.send(name(), request);
			}
		};
	}
}
