package io.github.tqha1011.herald_backend.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.Notification;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;
import io.github.tqha1011.herald_backend.notification.NotificationRepository;
import io.github.tqha1011.herald_backend.notification.NotificationStatus;
import io.github.tqha1011.herald_backend.notification.Priority;
import io.github.tqha1011.herald_backend.outbox.OutboxEntry;
import io.github.tqha1011.herald_backend.outbox.OutboxRepository;
import io.github.tqha1011.herald_backend.queue.StreamName;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class DlqApiTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	NotificationRepository notifications;

	@Autowired
	OutboxRepository outbox;

	@Autowired
	TransactionTemplate tx;

	@Test
	void listsDeadNotificationsWithTheirError() throws Exception {
		Notification dead = dead(null);

		mvc.perform(get("/v1/dlq").param("size", "200"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[*].id", hasItem(dead.getPublicId().toString())))
				.andExpect(jsonPath("$[?(@.id == '%s')].lastError".formatted(dead.getPublicId()), hasItem("boom")));
	}

	@Test
	void replayQueuesItOnceOnItsOwnStream() throws Exception {
		Notification dead = dead(null);

		replay(dead.getPublicId()).andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("QUEUED"));
		replay(dead.getPublicId()).andExpect(status().isConflict());

		Notification queued = notifications.findById(dead.getId()).orElseThrow();
		assertThat(queued.getStatus()).isEqualTo(NotificationStatus.QUEUED);
		// The attempt numbers keep counting; the retry budget starts again from here.
		assertThat(queued.getAttemptCount()).isEqualTo(1);
		assertThat(queued.getReplayedAtAttempt()).isEqualTo(1);
		assertThat(outboxRowsOf(dead)).extracting(OutboxEntry::getStream).containsExactly(StreamName.OTP.key());
		mvc.perform(get("/v1/dlq").param("size", "200"))
				.andExpect(jsonPath("$[*].id", not(hasItem(dead.getPublicId().toString()))));
	}

	@Test
	void expiredNotificationCannotBeReplayed() throws Exception {
		Notification dead = dead(Instant.now().minusSeconds(5));

		replay(dead.getPublicId()).andExpect(status().isConflict());

		assertThat(notifications.findById(dead.getId()).orElseThrow().getStatus()).isEqualTo(NotificationStatus.DEAD);
		assertThat(outboxRowsOf(dead)).isEmpty();
	}

	@Test
	void unknownIdIsNotFound() throws Exception {
		replay(UUID.randomUUID()).andExpect(status().isNotFound());
	}

	@Test
	void pageSizeIsLimited() throws Exception {
		mvc.perform(get("/v1/dlq").param("size", "201")).andExpect(status().isBadRequest());
		mvc.perform(get("/v1/dlq").param("page", "-1")).andExpect(status().isBadRequest());
	}

	private org.springframework.test.web.servlet.ResultActions replay(UUID publicId) throws Exception {
		return mvc.perform(post("/v1/dlq/{id}/replay", publicId));
	}

	private Notification dead(Instant expiresAt) {
		Notification n = notifications.saveAndFlush(Notification.builder()
				.clientId("dlq-test")
				.idempotencyKey(UUID.randomUUID().toString())
				.requestHash(new byte[32])
				.channel(Channel.SMS)
				.priority(Priority.OTP)
				.recipient("+84901234567")
				.payload(new NotificationPayload("hi", null))
				.expiresAt(expiresAt)
				.build());
		tx.executeWithoutResult(status -> {
			Instant now = Instant.now();
			notifications.claimForSending(n.getId(), now, now.plusSeconds(30));
			notifications.markDead(n.getId(), 1, now, "boom", "primary");
		});
		return n;
	}

	private List<OutboxEntry> outboxRowsOf(Notification n) {
		return outbox.findAll().stream().filter(row -> row.getNotificationId().equals(n.getId())).toList();
	}
}
