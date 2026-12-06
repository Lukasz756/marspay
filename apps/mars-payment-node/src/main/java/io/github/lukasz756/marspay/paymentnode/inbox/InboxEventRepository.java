package io.github.lukasz756.marspay.paymentnode.inbox;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

interface InboxEventRepository extends JpaRepository<InboxEvent, UUID> {

    @Query(value = """
        SELECT *
        FROM inbox_event
        WHERE event_id = :eventId
          AND status = 'PROCESSING'
          AND locked_by = :workerId
          AND claim_token = :claimToken
          AND locked_until > statement_timestamp()
        FOR UPDATE
        """, nativeQuery = true)
    Optional<InboxEvent> findOwnedForUpdate(
            @Param("eventId") UUID eventId,
            @Param("workerId") String workerId,
            @Param("claimToken") UUID claimToken
    );

    @Modifying
    @Query(value = """
        INSERT INTO inbox_event (
            event_id, source, aggregate_type, aggregate_id, event_type, payload,
            status, attempt_count, available_at, version, received_at, updated_at
        ) VALUES (
            :eventId, :source, :aggregateType, :aggregateId, :eventType, :payload,
            'PENDING', 0, :availableAt, 0, statement_timestamp(), statement_timestamp()
        )
        ON CONFLICT (event_id) DO NOTHING
        """, nativeQuery = true)
    int insertIfAbsent(
            @Param("eventId") UUID eventId,
            @Param("source") String source,
            @Param("aggregateType") String aggregateType,
            @Param("aggregateId") UUID aggregateId,
            @Param("eventType") String eventType,
            @Param("payload") String payload,
            @Param("availableAt") Instant availableAt
    );
}