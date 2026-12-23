package io.github.tqha1011.herald_backend.worker;

import io.github.tqha1011.herald_backend.outbox.OutboxEntry;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Read-only queue view for workers: unpublished outbox rows joined with their notification.
 * Extends {@link Repository} (not JpaRepository) so only the methods declared here exist.
 */
public interface DispatchRepository extends Repository<OutboxEntry, Long> {

    /**
     * Claims up to {@code limit} unpublished outbox rows, oldest first, and returns them joined with
     * their notification. Concurrent workers skip rows another worker already holds.
     *
     * <p>The row lock lives until the surrounding transaction ends, so call this inside the same
     * transaction that marks the rows as taken.
     */
    default List<DispatchItem> findUnpublished(int limit) {
        List<Long> ids = lockUnpublishedIds(limit);
        return ids.isEmpty() ? List.of() : loadItems(ids);
    }

    /**
     * Step 1: lock the rows. Native because JPQL cannot express SKIP LOCKED reliably. Returns plain ids
     * on purpose: a native query cannot map {@code channel} and {@code payload} (jsonb) onto the
     * {@link DispatchItem} record's {@code Channel} and {@code Map}.
     */
    @Query(value = """
            select o.id
            from outbox o
            where o.published_at is null
            order by o.id
            limit :limit
            for update skip locked
            """, nativeQuery = true)
    List<Long> lockUnpublishedIds(@Param("limit") int limit);

    /**
     * Step 2: typed read of the rows locked in step 1.
     */
    @Query("""
            select new io.github.tqha1011.herald_backend.worker.DispatchItem(
                o.id, n.id, n.publicId, n.channel, n.recipient, n.payload, n.attemptCount, n.expiresAt)
            from OutboxEntry o join Notification n on n.id = o.notificationId
            where o.id in :ids
            order by o.id
            """)
    List<DispatchItem> loadItems(@Param("ids") List<Long> ids);

    /** The data needed to send one notification. Call after claiming it. */
    @Query("""
            select new io.github.tqha1011.herald_backend.worker.DispatchItem(
                n.id, n.publicId, n.channel, n.recipient, n.payload, n.attemptCount, n.expiresAt)
            from Notification n
            where n.id = :id
            """)
    Optional<DispatchItem> findByNotificationId(@Param("id") Long notificationId);

    @Modifying
    @Query("""
            update OutboxEntry o 
                        set o.publishedAt = :now
                        where o.id in :outboxIds""")
    void markOutboxSent(@Param("outboxIds") List<Long> outboxIds, @Param("now") Instant now);
}
