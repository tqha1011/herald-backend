package io.github.tqha1011.herald_backend.outbox;


import io.github.tqha1011.herald_backend.TestcontainersConfiguration;
import io.github.tqha1011.herald_backend.notification.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
public class ReconcilerTest {

    @Autowired
    OutboxRepository outbox;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    NotificationRepository notifications;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    Reconciler reconciler;


    private Notification enqueue(String recipient, Instant expiresAt, int attemptCount) {
        return enqueue(recipient, expiresAt, attemptCount, 0);
    }

    private Notification enqueue(String recipient, Instant expiresAt, int attemptCount, int replayedAtAttempt) {
        Notification n = notifications.saveAndFlush(Notification.builder()
                .clientId("worker-test")
                .idempotencyKey(UUID.randomUUID().toString())
                .requestHash(new byte[32])
                .channel(Channel.SMS)
                .priority(Priority.TXN)
                .recipient(recipient)
                .payload(new NotificationPayload("hello", null))
                .expiresAt(expiresAt)
                .attemptCount(attemptCount)
                .replayedAtAttempt(replayedAtAttempt)
                .build());
        outbox.saveAndFlush(OutboxEntry.builder().publishedAt(Instant.now()).notificationId(n.getId()).stream("notif:txn").build());
        return n;
    }

    private List<OutboxEntry> outboxRowsOf(Notification n) {
        return outbox.findAll().stream().filter(row -> row.getNotificationId().equals(n.getId())).toList();
    }

    private void makeWaiting(Notification n){
        tx.executeWithoutResult(status -> {
            Instant now = Instant.now();
            notifications.claimForSending(n.getId(), now, now.plusSeconds(30));
            notifications.markRetryWait(n.getId(), 1, now, now.plusSeconds(30),
                    "timeout", "primary");
        });
    }


    @Test
    void requeuesAStaleNotification() {
        Notification stale = enqueue("+84901234567",
                Instant.now().minusSeconds(60), 1);

        jdbc.update("update notifications set updated_at = now() - interval '10 minutes' where id = ?",
                stale.getId());

        reconciler.reconcile();

        assertThat(outboxRowsOf(stale).size()).isEqualTo(2);
        assertThat(outboxRowsOf(stale)).filteredOn(row -> row.getPublishedAt() == null).hasSize(1);
    }

    @Test
    void leaveAFreshNotification(){
        Notification fresh = enqueue("+84901234567",
                Instant.now().plusSeconds(60), 1);

        reconciler.reconcile();

        assertThat(outboxRowsOf(fresh)).hasSize(1);
        assertThat(outboxRowsOf(fresh)).filteredOn(row -> row.getPublishedAt() == null).hasSize(0);
    }

    @Test
    void leavesARetryThatIsStillWaitingForItsNextAttempt(){
        Notification waiting = enqueue("+84901234567",
                Instant.now().minusSeconds(60), 1);
        makeWaiting(waiting);
        jdbc.update("update notifications set updated_at = now() - interval '10 minutes' where id = ?", waiting.getId());

        reconciler.reconcile();

        assertThat(outboxRowsOf(waiting)).hasSize(1);
        assertThat(outboxRowsOf(waiting)).filteredOn(row -> row.getPublishedAt() == null).hasSize(0);
    }

    @Test
    void requeuesASendingNotificationWhoseLeaseExpiredLongAgo(){
        Notification sending = enqueue("+84901234567",
                Instant.now().minusSeconds(60), 1);

        tx.executeWithoutResult(status -> {
            Instant now = Instant.now();
            notifications.claimForSending(sending.getId(), now.minusSeconds(600), now.minusSeconds(570));
        });

        reconciler.reconcile();

        assertThat(outboxRowsOf(sending).size()).isEqualTo(2);
        assertThat(outboxRowsOf(sending)).filteredOn(row -> row.getPublishedAt() == null).hasSize(1);
    }


    // One notification with two outbox rows: one published, one still unpublished.
    // The unpublished row means the relay has not pushed it yet, so nothing is lost and the reconciler
    // skips the whole notification: still 2 rows, only 1 of them unpublished.
    @Test
    void leavesANotificationStillWaitingForTheRelay(){
        Notification waiting = enqueue("+84901234567",
                Instant.now().minusSeconds(60), 1);
        outbox.saveAndFlush(
                OutboxEntry.builder().notificationId(waiting.getId()).stream("notif:txn").build()
        );
        jdbc.update("update notifications set updated_at = now() - interval '10 minutes' where id = ?",
                waiting.getId());
        reconciler.reconcile();

        assertThat(outboxRowsOf(waiting)).hasSize(2);
        assertThat(outboxRowsOf(waiting)).filteredOn(row -> row.getPublishedAt() == null).hasSize(1);
    }
}
