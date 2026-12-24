package io.github.tqha1011.herald_backend.provider.sim;

import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.tqha1011.herald_backend.notification.Channel;
import io.github.tqha1011.herald_backend.provider.Outcome;
import io.github.tqha1011.herald_backend.provider.ProviderProperties;
import io.github.tqha1011.herald_backend.provider.SendRequest;
import io.github.tqha1011.herald_backend.provider.sim.SimProviderClient.Config;
import lombok.RequiredArgsConstructor;

/** The simulator as a vendor-style HTTP API, so timeouts and status codes are real. */
@RestController
@RequestMapping("/sim")
@RequiredArgsConstructor
public class SimProviderController {

	private final SimProviderClient sim;
	private final ProviderProperties properties;

	@PostMapping("/send")
	public ResponseEntity<Void> send(@RequestBody SendRequest request) throws InterruptedException {
		Outcome outcome = sim.sendRequest(request);
		return switch (outcome.status()) {
			case OK -> ResponseEntity.ok().build();
			case REJECTED -> ResponseEntity.unprocessableContent().build();
			case RATE_LIMITED -> ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
			case ERROR -> ResponseEntity.internalServerError().build();
			case TIMEOUT -> {
				// Already in the ledger, so this is the "accepted but the answer never came" case.
				Thread.sleep(properties.readTimeoutMs() * 2L);
				yield ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).build();
			}
		};
	}

	/** Ground truth for the lost/duplicated metric, both keyed by the notification's public id. */
	public record Ledger(Map<UUID, Long> ledger, Map<UUID, Long> delivered) {
	}

	@GetMapping("/ledger")
	public Ledger ledger() {
		return new Ledger(sim.ledger(), sim.delivered());
	}

	/** The simulator has one config for now, so {@code name} and {@code channel} are not used yet. */
	@PutMapping("/providers/{name}/channels/{channel}")
	public ResponseEntity<Void> tune(@PathVariable String name, @PathVariable Channel channel,
			@RequestBody Config config) {
		sim.configure(config);
		return ResponseEntity.noContent().build();
	}
}
