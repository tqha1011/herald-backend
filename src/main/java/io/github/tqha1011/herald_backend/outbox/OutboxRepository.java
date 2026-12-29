package io.github.tqha1011.herald_backend.outbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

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
     * Deletes up to {@code limit} rows published before {@code before}, oldest first, and returns how many.
     * Unpublished rows have no {@code published_at}, so they never match. Several instances can run it at
     * once, the rows are taken with SKIP LOCKED.
     */
    @Modifying
    @Query(value = """
            with old as materialized (
                select id from outbox
                where published_at < :before
                order by published_at
                limit :limit
                for update skip locked
            )
            delete from outbox o using old where o.id = old.id""", nativeQuery = true)
    int deletePublishedBefore(@Param("before") Instant before, @Param("limit") int limit);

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


    /**
     * Puts up to {@code limit} unfinished notifications that have not moved since {@code until} (now minus
     * the allowed age) back into the outbox and returns how many. Rows that still have an unpublished
     * outbox entry are only waiting for the relay, so they are left alone. Setting {@code updated_at}
     * keeps the next round from taking the same rows again.
     */
    @Modifying
    @Query(value = """
            with stale as (
                select n.id, n.priority from notifications n
                where n.updated_at < :until
                  and (n.status = 'QUEUED'
                    or (n.status = 'RETRY_WAIT' and n.next_attempt_at is null)
                    or (n.status = 'SENDING' and n.lease_until < :until))
                  and not exists (
                    select 1 from outbox o
                    where o.notification_id = n.id and o.published_at is null)
                order by n.updated_at
                limit :limit
                for update skip locked
            ), touched as (
                update notifications n
                set updated_at = :now
                from stale where n.id = stale.id
            )
            insert into outbox (notification_id, stream)
            select id, 'notif:' || lower(priority) from stale""", nativeQuery = true)
    int reconciler(@Param("now") Instant now, @Param("until") Instant until, @Param("limit") int limit);

    @Query(value = """
            select cast(extract(epoch from :now - created_at) as double precision)
            from outbox
            where published_at is null and stream = :stream
            order by id
            limit 1
            """, nativeQuery = true)
    Optional<Double> oldestUnpublishedAge(@Param("stream") String stream, @Param("now") Instant now);
}
