package io.github.tqha1011.herald_backend.realtime;

import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * The browsers connected to this instance. Events are not kept: a client only gets what is published while
 * it is connected, and Postgres stays the source of truth.
 */
@Component
public class SseHub implements SmartLifecycle {

	private final Set<SseEmitter> clients = ConcurrentHashMap.newKeySet();
	private volatile boolean running;

	public SseEmitter subscribe() {
		// 0 means no timeout: the page stays connected for as long as it is open.
		SseEmitter client = new SseEmitter(0L);
		client.onCompletion(() -> clients.remove(client));
		client.onTimeout(() -> clients.remove(client));
		client.onError(e -> clients.remove(client));
		clients.add(client);
		// Sends the response headers now, so the browser knows it is connected before the first event.
		send(client, SseEmitter.event().comment("connected"));
		return client;
	}

	public void broadcast(String json) {
		clients.forEach(client -> send(client, SseEmitter.event().data(json)));
	}

	@Override
	public void start() {
		running = true;
	}

	/**
	 * A stream never ends by itself and the graceful shutdown waits for every open request, so they are
	 * ended here. The default phase of {@link SmartLifecycle} is stopped before the web server.
	 */
	@Override
	public void stop() {
		running = false;
		clients.forEach(SseEmitter::complete);
		clients.clear();
	}

	@Override
	public boolean isRunning() {
		return running;
	}

	/** A client that cannot be written to has gone, so it is dropped and the others still get the event. */
	private void send(SseEmitter client, SseEmitter.SseEventBuilder event) {
		try {
			client.send(event);
		}
		catch (IOException | IllegalStateException e) {
			clients.remove(client);
		}
	}
}
