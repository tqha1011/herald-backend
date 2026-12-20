package io.github.tqha1011.herald_backend.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.outbox.OutboxEntry;
import io.github.tqha1011.herald_backend.outbox.OutboxRepository;
import io.github.tqha1011.herald_backend.provider.Provider;
import io.github.tqha1011.herald_backend.provider.ProviderRepository;

/**
 * Flyway applies V1 on an empty Postgres and Hibernate validates the entities against it.
 * If an entity and the migration disagree, the context fails to start and this test fails.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
class SchemaMigrationTest {

	@Autowired
	NotificationRepository notifications;

	@Autowired
	OutboxRepository outbox;

	@Autowired
	DeliveryAttemptRepository attempts;

	@Autowired
	ProviderRepository providers;

	private Notification.NotificationBuilder sample(String key) {
		return Notification.builder()
				.clientId("client-a")
				.idempotencyKey(key)
				.requestHash(new byte[32])
				.channel(Channel.SMS)
				.priority(Priority.OTP)
				.recipient("+84901234567")
				.payload(Map.of("body", "Your code is 123456"));
	}

	@Test
	void schemaMatchesEntitiesAndRoundTrips() {
		Notification saved = notifications.saveAndFlush(sample("round-trip").build());

		assertThat(saved.getId()).isNotNull();
		Notification found = notifications.findById(saved.getId()).orElseThrow();
		assertThat(found.getStatus()).isEqualTo(NotificationStatus.QUEUED);
		assertThat(found.getPayload()).containsEntry("body", "Your code is 123456");
		assertThat(found.getCreatedAt()).isNotNull();

		outbox.saveAndFlush(OutboxEntry.builder().notificationId(saved.getId()).stream("notif:otp").build());
		attempts.saveAndFlush(DeliveryAttempt.builder().notificationId(saved.getId()).attemptNo(1)
				.provider("primary").outcome(AttemptOutcome.OK).latencyMs(12).build());

		assertThat(attempts.findByNotificationIdOrderByAttemptNoAsc(saved.getId())).hasSize(1);
	}

	@Test
	void duplicateIdempotencyKeyForSameClientIsRejectedByTheDatabase() {
		notifications.saveAndFlush(sample("dup-key").build());

		assertThatThrownBy(() -> notifications.saveAndFlush(sample("dup-key").build()))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void providersAreSeededAndTunable() {
		Provider primary = providers.findById("primary").orElseThrow();
		assertThat(primary.getChannel()).isEqualTo(Channel.SMS);
		assertThat(providers.findById("secondary")).isPresent();

		primary.tune(200, 0.25, 0.1, 500, true);
		providers.saveAndFlush(primary);

		Provider reloaded = providers.findById("primary").orElseThrow();
		assertThat(reloaded.getLatencyMs()).isEqualTo(200);
		assertThat(reloaded.getErrorRate()).isEqualTo(0.25);
		assertThat(reloaded.isDedupe()).isTrue();
	}

	@Test
	void attemptWithUnknownProviderIsRejectedByTheDatabase() {
		Notification saved = notifications.saveAndFlush(sample("fk-provider").build());

		assertThatThrownBy(() -> attempts.saveAndFlush(DeliveryAttempt.builder().notificationId(saved.getId())
				.attemptNo(1).provider("no-such-provider").outcome(AttemptOutcome.OK).build()))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void providerRejectsOutOfRangeRates() {
		Provider primary = providers.findById("primary").orElseThrow();

		assertThatThrownBy(() -> primary.tune(10, 1.5, 0, 100, false))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void sameKeyForDifferentClientIsAllowed() {
		notifications.saveAndFlush(sample("shared-key").build());

		Notification other = sample("shared-key").clientId("client-b").build();
		assertThat(notifications.saveAndFlush(other).getId()).isNotNull();
	}
}
