package io.github.tqha1011.herald_backend.provider.http;

import java.net.SocketTimeoutException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import io.github.tqha1011.herald_backend.notification.AttemptOutcome;
import io.github.tqha1011.herald_backend.provider.Outcome;
import io.github.tqha1011.herald_backend.provider.ProviderClient;
import io.github.tqha1011.herald_backend.provider.SendRequest;
import lombok.RequiredArgsConstructor;

/**
 * Calls a provider over HTTP. This is the only place that catches HTTP exceptions: a timeout is how
 * the HTTP library reports "unknown", so it is turned into {@link AttemptOutcome#TIMEOUT} here and
 * the worker only ever branches on {@link Outcome}.
 *
 * <p>The request id travels as {@code Idempotency-Key}, so a retry after a timeout is the same
 * request from the provider's point of view.
 */
@Service
@Primary
@ConditionalOnProperty(name = "herald.provider.mode", havingValue = "http", matchIfMissing = true)
@RequiredArgsConstructor
public class HttpProviderClient implements ProviderClient {

	private final RestClient providerRestClient;

	@Override
	public String name() {
		return "primary";
	}

	@Override
	public Outcome sendRequest(SendRequest request) {
		long start = System.nanoTime();
		try {
			providerRestClient.post()
					.uri("/sim/send")
					.header("Idempotency-Key", request.requestId().toString())
					.body(request)
					.retrieve()
					.toBodilessEntity();
			return new Outcome(AttemptOutcome.OK, elapsedMs(start), null, null);
		} catch (RestClientResponseException e) {
			int status = e.getStatusCode().value();
			return new Outcome(classify(status), elapsedMs(start), e.getStatusText(), "HTTP_" + status);
		} catch (RestClientException e) {
			// No response at all: the provider may or may not have processed the request.
			if (isReadTimeout(e)) {
				return new Outcome(AttemptOutcome.TIMEOUT, elapsedMs(start), "no response in time", "TIMEOUT");
			}
			return new Outcome(AttemptOutcome.ERROR, elapsedMs(start), e.getMessage(), "IO_ERROR");
		}
	}

	private static AttemptOutcome classify(int status) {
		if (status == 429) {
			return AttemptOutcome.RATE_LIMITED;
		}
		if (status >= 500) {
			return AttemptOutcome.ERROR;
		}
		// Other 4xx: the provider refused it, and the same request would be refused again.
		return AttemptOutcome.REJECTED;
	}

	/** A connect timeout is not "unknown": nothing was sent. Only a wait for the response is. */
	private static boolean isReadTimeout(Throwable e) {
		for (Throwable t = e; t != null; t = t.getCause()) {
			if (t instanceof HttpConnectTimeoutException) {
				return false;
			}
			if (t instanceof HttpTimeoutException || t instanceof SocketTimeoutException) {
				return true;
			}
		}
		return false;
	}

	private static int elapsedMs(long startNanos) {
		return (int) ((System.nanoTime() - startNanos) / 1_000_000);
	}
}
