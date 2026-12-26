package io.github.tqha1011.herald_backend.provider.sim;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.provider.ProviderProperties;
import io.github.tqha1011.herald_backend.provider.SendRequest;

class SimLedgerApiTest {

	@Test
	void reportsRequestsAndRealDeliveries() throws Exception {
		var properties = new ProviderProperties(0, BigDecimal.ZERO, 60_000, "http://localhost", 1000, 1000);
		var sim = new SimProviderClient(properties);
		var mvc = MockMvcBuilders.standaloneSetup(new SimProviderController(sim, properties)).build();
		UUID id = UUID.randomUUID();
		var request = SendRequest.of(id, Channel.SMS, "+84901234567", null, "hi");
		sim.configure(new SimProviderClient.Config(0, 0, 0, 1000, true));

		sim.sendRequest(request);
		sim.sendRequest(request);

		mvc.perform(get("/sim/ledger"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.ledger['%s']".formatted(id)).value(2))
				.andExpect(jsonPath("$.delivered['%s']".formatted(id)).value(1));
	}

	@Test
	void eachProviderIsCalledAndTunedByName() throws Exception {
		var properties = new ProviderProperties(0, BigDecimal.ZERO, 60_000, "http://localhost", 1000, 1000);
		var sim = new SimProviderClient(properties);
		var mvc = MockMvcBuilders.standaloneSetup(new SimProviderController(sim, properties)).build();
		String body = """
				{"requestId":"%s","channel":"SMS","recipient":"+84901234567","body":"hi"}""";

		mvc.perform(put("/sim/providers/primary/channels/SMS")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"latencyMs\":0,\"errorRate\":1,\"timeoutRate\":0,\"rateLimitPerSec\":1000,\"dedupe\":false}"))
				.andExpect(status().isNoContent());

		mvc.perform(post("/sim/providers/primary/send")
						.contentType(MediaType.APPLICATION_JSON).content(body.formatted(UUID.randomUUID())))
				.andExpect(status().isInternalServerError());
		mvc.perform(post("/sim/providers/secondary/send")
						.contentType(MediaType.APPLICATION_JSON).content(body.formatted(UUID.randomUUID())))
				.andExpect(status().isOk());
	}
}
