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
}
