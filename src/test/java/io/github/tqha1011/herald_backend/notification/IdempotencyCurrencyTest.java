package io.github.tqha1011.herald_backend.notification;

import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@AutoConfigureMockMvc
class IdempotencyCurrencyTest {

    private static final int THREADS = 50;

    @Autowired
    NotificationService notificationService;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    private NotificationRepository notificationRepository;


    @Test
    void sameKeyFiftyConcurrentRequestsCreateOneRow() throws Exception {
        String key = UUID.randomUUID().toString();
        var request = new NewNotification("concurrency-test", key, Channel.SMS, Priority.TXN,
                "+84901234567", new NotificationPayload("hello", null), null);

        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch go = new CountDownLatch(1);

        List<Future<Notification>> futures = new ArrayList<>();

        for(int i = 0; i < THREADS; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await(); // await the signal to start
                return notificationService.create(request);
            }));
        }

        ready.await(); // wait for all threads to be ready
        go.countDown(); // signal all threads to start

        Set<UUID> publicIds = new HashSet<>();
        for(Future<Notification> future : futures) {
            Notification notification = future.get(10, TimeUnit.SECONDS);
            publicIds.add(notification.getPublicId());
        }
        pool.shutdown();
        // Assert that only one row was created
        assertEquals(1, publicIds.size(), "Expected only one unique notification to be created");
        var row = notificationRepository.findByClientIdAndIdempotencyKey("concurrency-test", key).orElseThrow();
        assertThat(row.getPublicId()).isEqualTo(publicIds.iterator().next());
        Long outboxRows = jdbc.sql("select count(*) from outbox where notification_id = ?")
                .param(row.getId())
                .query(Long.class)
                .single();
        assertThat(outboxRows).isEqualTo(1L);
    }
}
