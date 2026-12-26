package io.github.tqha1011.herald_backend.provider.http;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Fallback;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import io.github.tqha1011.herald_backend.provider.ProviderProperties;

@Configuration
@ConditionalOnProperty(name = "herald.provider.mode", havingValue = "http", matchIfMissing = true)
public class ProviderHttpConfig {

	@Bean
	RestClient providerRestClient(ProviderProperties properties) {
		return restClient(properties);
	}

	@Bean
	@Primary
	HttpProviderClient primaryProvider(RestClient providerRestClient) {
		return new HttpProviderClient("primary", providerRestClient);
	}

	@Bean
	@Fallback
	HttpProviderClient secondaryProvider(RestClient providerRestClient) {
		return new HttpProviderClient("secondary", providerRestClient);
	}

	/** Static so a test can build the same client without starting the context. */
	public static RestClient restClient(ProviderProperties properties) {
		HttpClient httpClient = HttpClient.newBuilder()
				.connectTimeout(Duration.ofMillis(properties.connectTimeoutMs()))
				.build();
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
		factory.setReadTimeout(Duration.ofMillis(properties.readTimeoutMs()));
		return RestClient.builder()
				.baseUrl(properties.baseUrl())
				.requestFactory(factory)
				.build();
	}
}
