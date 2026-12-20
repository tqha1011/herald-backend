package io.github.tqha1011.herald_backend.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.NewNotification;
import io.github.tqha1011.herald_backend.notification.Notification;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;
import io.github.tqha1011.herald_backend.notification.NotificationRepository;
import io.github.tqha1011.herald_backend.notification.NotificationService;
import io.github.tqha1011.herald_backend.notification.NotificationStatus;
import io.github.tqha1011.herald_backend.notification.Priority;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class NotificationApiTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	NotificationService service;

	@Autowired
	NotificationRepository notifications;

	private static String body(String recipient) {
		return """
				{"channel":"EMAIL","priority":"TXN","recipient":"%s","body":"hello","subject":"hi"}
				""".formatted(recipient);
	}

	private ResultActions send(String client, String key, String json) throws Exception {
		return mvc.perform(post("/v1/notifications")
				.header("X-Client-Id", client)
				.header("Idempotency-Key", key)
				.contentType(MediaType.APPLICATION_JSON)
				.content(json));
	}

	@Test
	void acceptsAndStoresPayloadWithSubject() throws Exception {
		String client = "api-" + UUID.randomUUID();

		send(client, "k1", body("a@example.com"))
				.andExpect(status().isAccepted())
				.andExpect(jsonPath("$.id").exists())
				.andExpect(jsonPath("$.status").value("QUEUED"));

		Notification saved = notifications.findByClientIdAndIdempotencyKey(client, "k1").orElseThrow();
		assertThat(saved.getPayload()).isEqualTo(new NotificationPayload("hello", "hi"));
		assertThat(saved.getStatus()).isEqualTo(NotificationStatus.QUEUED);
	}

	@Test
	void sameKeyAndSameRequestReturnsTheOriginal() throws Exception {
		String client = "api-" + UUID.randomUUID();

		String first = send(client, "k1", body("a@example.com")).andReturn().getResponse().getContentAsString();
		String second = send(client, "k1", body("a@example.com")).andExpect(status().isAccepted())
				.andReturn().getResponse().getContentAsString();

		assertThat(second).isEqualTo(first);
		assertThat(notifications.findAll().stream().filter(n -> n.getClientId().equals(client))).hasSize(1);
	}

	@Test
	void sameKeyWithDifferentRequestIsRejected() throws Exception {
		String client = "api-" + UUID.randomUUID();

		send(client, "k1", body("a@example.com")).andExpect(status().isAccepted());
		send(client, "k1", body("someone-else@example.com")).andExpect(status().isConflict());
	}

	@Test
	void sameKeyForDifferentClientsIsIndependent() throws Exception {
		send("api-" + UUID.randomUUID(), "shared", body("a@example.com")).andExpect(status().isAccepted());
		send("api-" + UUID.randomUUID(), "shared", body("a@example.com")).andExpect(status().isAccepted());
	}

	@Test
	void missingIdempotencyKeyIsABadRequest() throws Exception {
		mvc.perform(post("/v1/notifications")
				.contentType(MediaType.APPLICATION_JSON)
				.content(body("a@example.com")))
				.andExpect(status().isBadRequest());
	}

	@Test
	void invalidBodyIsABadRequest() throws Exception {
		send("api-" + UUID.randomUUID(), "k1", """
				{"channel":"EMAIL","priority":"TXN","recipient":"","body":""}
				""").andExpect(status().isBadRequest());
	}

	@Test
	void otpGetsADefaultDeadline() throws Exception {
		String client = "api-" + UUID.randomUUID();

		send(client, "otp", """
				{"channel":"SMS","priority":"OTP","recipient":"+84901234567","body":"123456"}
				""").andExpect(status().isAccepted());

		assertThat(notifications.findByClientIdAndIdempotencyKey(client, "otp").orElseThrow().getExpiresAt())
				.isNotNull();
	}

	@Test
	void fiftyConcurrentRequestsWithTheSameKeyCreateOneRow() throws Exception {
		String client = "api-" + UUID.randomUUID();
		var request = new NewNotification(client, "race", Channel.SMS, Priority.TXN, "+84901234567",
				new NotificationPayload("hello", null), null);

		List<Notification> results = new ArrayList<>();
		try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
			List<Future<Notification>> futures = new ArrayList<>();
			for (int i = 0; i < 50; i++) {
				Callable<Notification> task = () -> service.create(request);
				futures.add(pool.submit(task));
			}
			for (Future<Notification> f : futures) {
				results.add(f.get());
			}
		}

		assertThat(results).extracting(Notification::getPublicId).containsOnly(results.getFirst().getPublicId());
		assertThat(notifications.findAll().stream().filter(n -> n.getClientId().equals(client))).hasSize(1);
	}
}
