package io.github.tqha1011.herald_backend.api;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import io.github.tqha1011.herald_backend.realtime.SseHub;
import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
public class StreamController {

	private final SseHub hub;

	/** Status changes of every notification, for the demo page. */
	@GetMapping(path = "/v1/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public SseEmitter stream() {
		return hub.subscribe();
	}
}
