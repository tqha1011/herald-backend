package io.github.tqha1011.herald_backend.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface OutboxRepository extends JpaRepository<OutboxEntry, Long> {

    @Query(value = """
            with unpublished as materialized (
                select id
                    from outbox
                    where published_at is null
                                and stream = :stream
                    order by id
                    limit :limit
                    for update skip locked
                )
                update outbox o
                set published_at = :now
                            from unpublished
                where o.id = unpublished.id
                returning o.*
            """, nativeQuery = true)
    List<OutboxEntry> findNotPublishedAndMark(
            @Param("stream") String stream,
            @Param("limit") int limit,
            @Param("now") Instant now
    );

    /**
     * Puts up to {@code limit} retries that are due back into the outbox and returns how many.
     * Clearing {@code next_attempt_at} in the same statement keeps the next round from taking them again.
     */
    @Modifying
    @Query(value = """
            with due as (
                select id, priority from notifications
                where status = 'RETRY_WAIT' and next_attempt_at <= :now
                order by next_attempt_at
                limit :limit
                for update skip locked
            ), cleared as (
                update notifications n
                set next_attempt_at = null, updated_at = :now
                from due where n.id = due.id
            )
            insert into outbox (notification_id, stream)
            select id, 'notif:' || lower(priority) from due""", nativeQuery = true)
    int requeueDueRetries(@Param("now") Instant now, @Param("limit") int limit);
}
