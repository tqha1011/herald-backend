package io.github.tqha1011.herald_backend.realtime;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.NewNotification;
import io.github.tqha1011.herald_backend.notification.Notification;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;
import io.github.tqha1011.herald_backend.notification.NotificationService;
import io.github.tqha1011.herald_backend.notification.Priority;

/** {@code GET /v1/stream} against a real server: what is published reaches every connected browser. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EventStreamTest {

	@Value("${local.server.port}")
	int port;

	@Autowired
	NotificationService service;

	@Autowired
	SseHub hub;

	private final HttpClient client = HttpClient.newHttpClient();
	private final List<InputStream> open = new ArrayList<>();

	@AfterEach
	void disconnect() throws Exception {
		for (InputStream stream : open) {
			stream.close();
		}
	}

	@Test
	void anAcceptedNotificationReachesEveryClient() throws Exception {
		BlockingQueue<String> first = connect();
		BlockingQueue<String> second = connect();

		Notification n = accept(UUID.randomUUID().toString());

		for (BlockingQueue<String> events : List.of(first, second)) {
			assertThat(eventsUntil(events, n)).last().asString()
					.contains("\"stage\":\"ACCEPTED\"", "\"stream\":\"TXN\"");
		}
	}

	@Test
	void aRepeatedRequestIsAnnouncedOnce() throws Exception {
		BlockingQueue<String> events = connect();
		String key = UUID.randomUUID().toString();

		Notification original = accept(key);
		accept(key);
		// Events arrive in order, so once a later one is here the repeat would be too.
		Notification later = accept(UUID.randomUUID().toString());

		assertThat(eventsUntil(events, later))
				.filteredOn(e -> e.contains(original.getPublicId().toString()))
				.hasSize(1);
	}

	@Test
	void aClientThatLeftDoesNotStopTheOthers() throws Exception {
		connect();
		open.getFirst().close();
		BlockingQueue<String> staying = connect();

		// The first send to a gone client is what finds out, so send more than once.
		for (int i = 0; i < 5; i++) {
			Notification n = accept(UUID.randomUUID().toString());
			assertThat(eventsUntil(staying, n)).isNotEmpty();
		}
	}

	/** A stream never ends by itself, and a shutdown waits for every request that has not ended. */
	@Test
	void stoppingClosesTheOpenStreams() throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/stream")).build();
		InputStream body = client.send(request, HttpResponse.BodyHandlers.ofInputStream()).body();
		open.add(body);

		hub.stop();

		var rest = CompletableFuture.supplyAsync(() -> {
			try {
				return body.readAllBytes();
			}
			catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
		assertThat(rest).succeedsWithin(Duration.ofSeconds(5));
		// The context is shared: a hub left stopped would be skipped at the real shutdown.
		hub.start();
	}

	private Notification accept(String idempotencyKey) {
		return service.create(new NewNotification("stream-test", idempotencyKey, Channel.SMS, Priority.TXN,
				"+84901234567", new NotificationPayload("hello", null), null));
	}

	/** Connects like a browser would and collects the {@code data:} lines. */
	private BlockingQueue<String> connect() throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/stream"))
				.header("Accept", "text/event-stream")
				.build();
		var response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
		assertThat(response.statusCode()).isEqualTo(200);
		InputStream body = response.body();
		open.add(body);

		var lines = new LinkedBlockingQueue<String>();
		Thread.ofVirtual().start(() -> {
			try (var reader = new java.io.BufferedReader(
					new java.io.InputStreamReader(body, StandardCharsets.UTF_8))) {
				reader.lines().filter(l -> l.startsWith("data:")).forEach(lines::add);
			}
			catch (Exception closed) {
				// The test closed the connection.
			}
		});
		return lines;
	}

	/** Everything received up to and including the first event about {@code n}. */
	private static List<String> eventsUntil(BlockingQueue<String> events, Notification n)
			throws InterruptedException {
		var seen = new ArrayList<String>();
		while (seen.isEmpty() || !seen.getLast().contains(n.getPublicId().toString())) {
			String next = events.poll(5, TimeUnit.SECONDS);
			assertThat(next).as("event for %s, after %s", n.getPublicId(), seen).isNotNull();
			seen.add(next);
		}
		return seen;
	}
}
