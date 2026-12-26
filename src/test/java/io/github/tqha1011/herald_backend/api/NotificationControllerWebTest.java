package io.github.tqha1011.herald_backend.api;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import io.github.tqha1011.herald_backend.notification.exception.NotificationNotFoundException;
import io.github.tqha1011.herald_backend.notification.NotificationService;

/** Web layer only: routing and status codes, with the service mocked. No database. */
@WebMvcTest(NotificationController.class)
class NotificationControllerWebTest {

	@Autowired
	MockMvc mvc;

	@MockitoBean
	NotificationService service;

	@Test
	void notFoundExceptionBecomes404() throws Exception {
		UUID id = UUID.randomUUID();
		when(service.view(id)).thenThrow(new NotificationNotFoundException(id));

		mvc.perform(get("/v1/notifications/{id}", id)).andExpect(status().isNotFound());
	}

	@Test
	void malformedIdBecomes400BeforeReachingTheService() throws Exception {
		mvc.perform(get("/v1/notifications/not-a-uuid")).andExpect(status().isBadRequest());
	}
}
