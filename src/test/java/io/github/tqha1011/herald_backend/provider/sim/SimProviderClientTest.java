package io.github.tqha1011.herald_backend.provider.sim;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.notification.AttemptOutcome;
import io.github.tqha1011.herald_backend.provider.ProviderProperties;
import io.github.tqha1011.herald_backend.provider.SendRequest;
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient.Config;

class SimProviderClientTest {

	private static SendRequest request(UUID id, String recipient) {
		return SendRequest.of(id, Channel.SMS, recipient, null, "Your code is 123456");
	}

	private static SimProviderClient sim(double errorRate, double timeoutRate, int rateLimitPerSec) {
		var sim = new SimProviderClient(new ProviderProperties(0, BigDecimal.ZERO, 60_000, "http://localhost", 1000, 1000));
		sim.configure(new Config(0, errorRate, timeoutRate, rateLimitPerSec, false));
		return sim;
	}

	@Test
	void okByDefault() {
		var outcome = sim(0, 0, 1000).sendRequest(request(UUID.randomUUID(), "+84901234567"));

		assertThat(outcome.status()).isEqualTo(AttemptOutcome.OK);
		assertThat(outcome.errorCode()).isNull();
	}

	@Test
	void eachOutcomeCanBeProducedOnDemand() {
		assertThat(sim(1, 0, 1000).sendRequest(request(UUID.randomUUID(), "+84901234567")).status())
				.isEqualTo(AttemptOutcome.ERROR);
		assertThat(sim(0, 1, 1000).sendRequest(request(UUID.randomUUID(), "+84901234567")).status())
				.isEqualTo(AttemptOutcome.TIMEOUT);
		assertThat(sim(0, 0, 1000).sendRequest(request(UUID.randomUUID(), " ")).status())
				.isEqualTo(AttemptOutcome.REJECTED);
	}

	@Test
	void rateLimitedOnceTheSecondsBudgetIsSpent() {
		var sim = sim(0, 0, 1);

		// 50 calls take far less than a second; at most one per window can be OK.
		var statuses = java.util.stream.IntStream.range(0, 50)
				.mapToObj(i -> sim.sendRequest(request(UUID.randomUUID(), "+84901234567")).status())
				.toList();

		assertThat(statuses).contains(AttemptOutcome.RATE_LIMITED);
	}

	@Test
	void ledgerCountsEveryRequestIncludingFailedAndDuplicates() {
		var sim = sim(1, 0, 1000);
		UUID id = UUID.randomUUID();
		UUID rejected = UUID.randomUUID();

		sim.sendRequest(request(id, "+84901234567"));
		sim.sendRequest(request(id, "+84901234567"));
		sim.sendRequest(request(rejected, ""));

		assertThat(sim.ledger()).containsEntry(id, 2L).containsEntry(rejected, 1L);
	}

	@Test
	void sameRequestGoesOutTwiceWithoutDedupeAndOnceWithIt() {
		UUID plain = UUID.randomUUID();
		var withoutDedupe = sim(0, 0, 1000);
		withoutDedupe.sendRequest(request(plain, "+84901234567"));
		withoutDedupe.sendRequest(request(plain, "+84901234567"));

		UUID deduped = UUID.randomUUID();
		var withDedupe = sim(0, 0, 1000);
		withDedupe.configure(new Config(0, 0, 0, 1000, true));
		withDedupe.sendRequest(request(deduped, "+84901234567"));
		var second = withDedupe.sendRequest(request(deduped, "+84901234567"));

		assertThat(withoutDedupe.delivered()).containsEntry(plain, 2L);
		assertThat(second.status()).isEqualTo(AttemptOutcome.OK);
		assertThat(withDedupe.delivered()).containsEntry(deduped, 1L);
		assertThat(withDedupe.ledger()).containsEntry(deduped, 2L);
	}

	@Test
	void failedRequestIsStillSentOnRetry() {
		UUID id = UUID.randomUUID();
		var sim = sim(0, 0, 1000);
		sim.configure(new Config(0, 1, 0, 1000, true));
		sim.sendRequest(request(id, "+84901234567"));
		assertThat(sim.delivered()).doesNotContainKey(id);

		sim.configure(new Config(0, 0, 0, 1000, true));
		sim.sendRequest(request(id, "+84901234567"));

		assertThat(sim.delivered()).containsEntry(id, 1L);
	}

	@Test
	void retryAfterATimeoutIsNotSentAgainWithDedupe() {
		UUID id = UUID.randomUUID();
		var sim = sim(0, 0, 1000);
		sim.configure(new Config(0, 0, 1, 1000, true));
		assertThat(sim.sendRequest(request(id, "+84901234567")).status()).isEqualTo(AttemptOutcome.TIMEOUT);

		sim.configure(new Config(0, 0, 0, 1000, true));
		sim.sendRequest(request(id, "+84901234567"));

		assertThat(sim.delivered()).containsEntry(id, 1L);
	}

	@Test
	void tuningOneIntegrationLeavesTheOthersAlone() {
		var sim = sim(0, 0, 1000);
		sim.configure("primary", Channel.SMS, new Config(0, 1, 0, 1000, false));

		assertThat(sim.send("primary", request(UUID.randomUUID(), "+84901234567")).status())
				.isEqualTo(AttemptOutcome.ERROR);
		assertThat(sim.send("secondary", request(UUID.randomUUID(), "+84901234567")).status())
				.isEqualTo(AttemptOutcome.OK);
		assertThat(sim.send("primary", SendRequest.of(UUID.randomUUID(), Channel.EMAIL, "a@b.co", "s", "hi")).status())
				.isEqualTo(AttemptOutcome.OK);
	}

	@Test
	void eachIntegrationHasItsOwnRateLimit() {
		var sim = sim(0, 0, 1);

		sim.send("primary", request(UUID.randomUUID(), "+84901234567"));

		assertThat(sim.send("secondary", request(UUID.randomUUID(), "+84901234567")).status())
				.isEqualTo(AttemptOutcome.OK);
	}

	@Test
	void secondProviderCannotKnowWhatTheFirstOneSent() {
		UUID id = UUID.randomUUID();
		var sim = sim(0, 0, 1000);
		sim.configure(new Config(0, 0, 0, 1000, true));

		sim.send("primary", request(id, "+84901234567"));
		sim.send("secondary", request(id, "+84901234567"));
		sim.send("secondary", request(id, "+84901234567"));

		// One per provider: the failover duplicate has to show up, a same-provider retry must not.
		assertThat(sim.delivered()).containsEntry(id, 2L);
		assertThat(sim.ledger()).containsEntry(id, 3L);
	}

	@Test
	void configuringEverythingDropsPerIntegrationTuning() {
		var sim = sim(0, 0, 1000);
		sim.configure("primary", Channel.SMS, new Config(0, 1, 0, 1000, false));

		sim.configure(new Config(0, 0, 0, 1000, false));

		assertThat(sim.send("primary", request(UUID.randomUUID(), "+84901234567")).status())
				.isEqualTo(AttemptOutcome.OK);
	}
}
