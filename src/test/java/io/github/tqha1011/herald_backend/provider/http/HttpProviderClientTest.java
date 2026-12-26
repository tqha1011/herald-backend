package io.github.tqha1011.herald_backend.provider.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import io.github.tqha1011.herald_backend.notification.AttemptOutcome;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.provider.ProviderProperties;
import io.github.tqha1011.herald_backend.provider.SendRequest;

class HttpProviderClientTest {

	private HttpServer server;
	private volatile int status = 200;
	private volatile long hangMs = 0;
	private final AtomicReference<String> idempotencyKey = new AtomicReference<>();
	private final AtomicReference<String> path = new AtomicReference<>();

	@BeforeEach
	void startStub() throws IOException {
		server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
		server.createContext("/sim/providers/", exchange -> {
			path.set(exchange.getRequestURI().getPath());
			idempotencyKey.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
			exchange.getRequestBody().readAllBytes();
			try {
				Thread.sleep(hangMs);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			try {
				exchange.sendResponseHeaders(status, -1);
			} catch (IOException ignored) {
				// the client already gave up
			}
			exchange.close();
		});
		server.start();
	}

	@AfterEach
	void stopStub() {
		server.stop(0);
	}

	private HttpProviderClient client(int readTimeoutMs) {
		var properties = new ProviderProperties(0, BigDecimal.ZERO, 60_000,
				"http://localhost:" + server.getAddress().getPort(), 500, readTimeoutMs);
		return new HttpProviderClient("secondary", ProviderHttpConfig.restClient(properties));
	}

	private static SendRequest request(UUID id) {
		return SendRequest.of(id, Channel.SMS, "+84901234567", null, "Your code is 123456");
	}

	@Test
	void okAndRequestIdTravelsAsIdempotencyKey() {
		UUID id = UUID.randomUUID();

		var outcome = client(1000).sendRequest(request(id));

		assertThat(outcome.status()).isEqualTo(AttemptOutcome.OK);
		assertThat(idempotencyKey.get()).isEqualTo(id.toString());
	}

	@Test
	void callsTheProviderItIsNamedAfter() {
		client(1000).sendRequest(request(UUID.randomUUID()));

		assertThat(path.get()).isEqualTo("/sim/providers/secondary/send");
	}

	@Test
	void statusCodesMapToOutcomes() {
		var client = client(1000);

		status = 429;
		assertThat(client.sendRequest(request(UUID.randomUUID())).status()).isEqualTo(AttemptOutcome.RATE_LIMITED);
		status = 500;
		assertThat(client.sendRequest(request(UUID.randomUUID())).status()).isEqualTo(AttemptOutcome.ERROR);
		status = 422;
		assertThat(client.sendRequest(request(UUID.randomUUID())).status()).isEqualTo(AttemptOutcome.REJECTED);
	}

	@Test
	void slowProviderBecomesTimeout() {
		hangMs = 1500;

		var outcome = client(300).sendRequest(request(UUID.randomUUID()));

		assertThat(outcome.status()).isEqualTo(AttemptOutcome.TIMEOUT);
		assertThat(outcome.latencyMs()).isBetween(250, 1200);
	}

	@Test
	void unreachableProviderIsErrorNotTimeout() {
		var client = client(300);
		stopStub();

		assertThat(client.sendRequest(request(UUID.randomUUID())).status()).isEqualTo(AttemptOutcome.ERROR);
	}
}
