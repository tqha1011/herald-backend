package io.github.tqha1011.herald_backend.api;

import java.util.List;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.github.tqha1011.herald_backend.notification.DlqService;
import io.github.tqha1011.herald_backend.notification.NotificationStatus;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/v1/dlq")
@RequiredArgsConstructor
public class DlqController {

	private final DlqService service;

	@GetMapping
	public List<DeadNotificationResponse> list(
			@RequestParam(defaultValue = "0") @Min(0) int page,
			@RequestParam(defaultValue = "50") @Min(1) @Max(200) int size) {
		return service.list(page, size).stream().map(DeadNotificationResponse::from).toList();
	}

	@PostMapping("/{id}/replay")
	public ResponseEntity<NotificationResponse> replay(@PathVariable UUID id) {
		service.replay(id);
		return ResponseEntity.accepted().body(new NotificationResponse(id, NotificationStatus.QUEUED));
	}
}
