package io.github.tqha1011.herald_backend.api;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.github.tqha1011.herald_backend.notification.NewNotification;
import io.github.tqha1011.herald_backend.notification.Notification;
import io.github.tqha1011.herald_backend.notification.NotificationPayload;
import io.github.tqha1011.herald_backend.notification.NotificationService;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/v1/notifications")
@RequiredArgsConstructor
public class NotificationController {

	private final NotificationService service;

	/** The API never calls a provider: it persists and answers 202. */
	@PostMapping
	public ResponseEntity<NotificationResponse> create(
			@RequestHeader("Idempotency-Key") @NotBlank String idempotencyKey,
			// Phase 1 has no auth, so the client id is a plain header with a default.
			@RequestHeader(value = "X-Client-Id", defaultValue = "default") @NotBlank String clientId,
			@RequestBody @Valid CreateNotificationRequest request) {
		Notification notification = service.create(new NewNotification(
				clientId,
				idempotencyKey,
				request.channel(),
				request.priority(),
				request.recipient(),
				new NotificationPayload(request.body(), request.subject()),
				request.expiresInSeconds()));
		return ResponseEntity.accepted().body(new NotificationResponse(notification.getPublicId(), notification.getStatus()));
	}

	/** {@code id} is the public id returned by the POST. Unknown id is 404, a malformed one is 400. */
	@GetMapping("/{id}")
	public NotificationDetailResponse get(@PathVariable UUID id) {
		return NotificationDetailResponse.from(service.view(id));
	}
}
