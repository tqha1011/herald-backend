package io.github.tqha1011.herald_backend.provider.sim;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.provider.OutcomeStatus;
import io.github.tqha1011.herald_backend.provider.SendRequest;
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient.Config;

class SimProviderClientTest {

	private static SendRequest request(UUID id, String recipient) {
		return SendRequest.of(id, Channel.SMS, recipient, null, "Your code is 123456");
	}

	private static SimProviderClient sim(double errorRate, double timeoutRate, int rateLimitPerSec) {
		return new SimProviderClient(new Config(0, errorRate, timeoutRate, rateLimitPerSec));
	}

	@Test
	void okByDefault() {
		var outcome = sim(0, 0, 1000).sendRequest(request(UUID.randomUUID(), "+84901234567"));

		assertThat(outcome.status()).isEqualTo(OutcomeStatus.OK);
		assertThat(outcome.errorCode()).isNull();
	}

	@Test
	void eachOutcomeCanBeProducedOnDemand() {
		assertThat(sim(1, 0, 1000).sendRequest(request(UUID.randomUUID(), "+84901234567")).status())
				.isEqualTo(OutcomeStatus.ERROR);
		assertThat(sim(0, 1, 1000).sendRequest(request(UUID.randomUUID(), "+84901234567")).status())
				.isEqualTo(OutcomeStatus.TIMEOUT);
		assertThat(sim(0, 0, 1000).sendRequest(request(UUID.randomUUID(), " ")).status())
				.isEqualTo(OutcomeStatus.REJECTED);
	}

	@Test
	void rateLimitedOnceTheSecondsBudgetIsSpent() {
		var sim = sim(0, 0, 1);

		// 50 calls take far less than a second; at most one per window can be OK.
		var statuses = java.util.stream.IntStream.range(0, 50)
				.mapToObj(i -> sim.sendRequest(request(UUID.randomUUID(), "+84901234567")).status())
				.toList();

		assertThat(statuses).contains(OutcomeStatus.RATE_LIMITED);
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
}
