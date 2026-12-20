package io.github.tqha1011.herald_backend.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.outbox.OutboxEntry;
import io.github.tqha1011.herald_backend.outbox.OutboxRepository;
import io.github.tqha1011.herald_backend.provider.Provider;
import io.github.tqha1011.herald_backend.provider.ProviderChannel;
import io.github.tqha1011.herald_backend.provider.ProviderChannelRepository;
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

	@Autowired
	ProviderChannelRepository providerChannels;

	private Notification.NotificationBuilder sample(String key) {
		return Notification.builder()
				.clientId("client-a")
				.idempotencyKey(key)
				.requestHash(new byte[32])
				.channel(Channel.SMS)
				.priority(Priority.OTP)
				.recipient("+84901234567")
				.payload(new NotificationPayload("Your code is 123456", null));
	}

	@Test
	void schemaMatchesEntitiesAndRoundTrips() {
		Notification saved = notifications.saveAndFlush(sample("round-trip").build());

		assertThat(saved.getId()).isNotNull();
		assertThat(saved.getPublicId()).isNotNull();
		assertThat(notifications.findByPublicId(saved.getPublicId())).isPresent();
		Notification found = notifications.findById(saved.getId()).orElseThrow();
		assertThat(found.getStatus()).isEqualTo(NotificationStatus.QUEUED);
		assertThat(found.getPayload().body()).isEqualTo("Your code is 123456");
		assertThat(found.getCreatedAt()).isNotNull();

		outbox.saveAndFlush(OutboxEntry.builder().notificationId(saved.getId()).stream("notif:otp").build());
		Long primarySms = primarySms().getId();
		attempts.saveAndFlush(DeliveryAttempt.builder().notificationId(saved.getId()).attemptNo(1)
				.providerChannelId(primarySms).outcome(AttemptOutcome.OK).latencyMs(12).build());

		assertThat(attempts.findByNotificationIdOrderByAttemptNoAsc(saved.getId())).hasSize(1);
	}

	@Test
	void publicIdsAreUniquePerNotification() {
		Notification a = notifications.saveAndFlush(sample("pub-a").build());
		Notification b = notifications.saveAndFlush(sample("pub-b").build());

		assertThat(a.getPublicId()).isNotEqualTo(b.getPublicId());
		assertThat(a.getId()).isNotEqualTo(b.getId());
	}

	@Test
	void duplicateIdempotencyKeyForSameClientIsRejectedByTheDatabase() {
		notifications.saveAndFlush(sample("dup-key").build());

		assertThatThrownBy(() -> notifications.saveAndFlush(sample("dup-key").build()))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	private ProviderChannel primarySms() {
		Provider primary = providers.findByName("primary").orElseThrow();
		return providerChannels.findByProviderIdAndChannel(primary.getId(), Channel.SMS).orElseThrow();
	}

	@Test
	void everyProviderIsSeededForEveryChannel() {
		assertThat(providers.findByName("primary")).isPresent();
		assertThat(providers.findByName("secondary")).isPresent();
		for (Channel channel : Channel.values()) {
			assertThat(providerChannels.findAll().stream().filter(pc -> pc.getChannel() == channel)).hasSize(2);
		}
	}

	@Test
	void providerChannelIsTunableIndependentlyOfOtherChannels() {
		ProviderChannel sms = primarySms();
		sms.tune(200, 0.25, 0.1, 500, true);
		providerChannels.saveAndFlush(sms);

		ProviderChannel reloaded = primarySms();
		assertThat(reloaded.getLatencyMs()).isEqualTo(200);
		assertThat(reloaded.getErrorRate()).isEqualTo(0.25);
		assertThat(reloaded.isDedupe()).isTrue();

		ProviderChannel email = providerChannels
				.findByProviderIdAndChannel(reloaded.getProviderId(), Channel.EMAIL).orElseThrow();
		assertThat(email.getErrorRate()).isZero();
	}

	@Test
	void providerChannelIsFoundByProviderNameAndChannel() {
		assertThat(providerChannels.findByProviderNameAndChannel("primary", Channel.EMAIL)).get()
				.extracting(ProviderChannel::getChannel).isEqualTo(Channel.EMAIL);
		assertThat(providerChannels.findByProviderNameAndChannel("nope", Channel.EMAIL)).isEmpty();
	}

	@Test
	void createAppendsAnAttemptRow() {
		Notification saved = notifications.saveAndFlush(sample("create-attempt").build());

		attempts.create(saved.getId(), 1, primarySms().getId(), AttemptOutcome.TIMEOUT, 2000, "TIMEOUT");
		attempts.create(saved.getId(), 2, primarySms().getId(), AttemptOutcome.OK, 35, null);

		assertThat(attempts.findByNotificationIdOrderByAttemptNoAsc(saved.getId()))
				.extracting(DeliveryAttempt::getAttemptNo, DeliveryAttempt::getOutcome, DeliveryAttempt::getErrorCode)
				.containsExactly(
						org.assertj.core.groups.Tuple.tuple(1, AttemptOutcome.TIMEOUT, "TIMEOUT"),
						org.assertj.core.groups.Tuple.tuple(2, AttemptOutcome.OK, null));
	}

	@Test
	void attemptWithUnknownProviderChannelIsRejectedByTheDatabase() {
		Notification saved = notifications.saveAndFlush(sample("fk-provider").build());

		assertThatThrownBy(() -> attempts.saveAndFlush(DeliveryAttempt.builder().notificationId(saved.getId())
				.attemptNo(1).providerChannelId(Long.MAX_VALUE).outcome(AttemptOutcome.OK).build()))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void providerRejectsOutOfRangeRates() {
		ProviderChannel primary = primarySms();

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
