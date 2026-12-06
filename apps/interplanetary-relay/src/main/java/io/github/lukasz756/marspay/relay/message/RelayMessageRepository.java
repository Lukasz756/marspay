package io.github.lukasz756.marspay.relay.message;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.UUID;

interface RelayMessageRepository extends JpaRepository<RelayMessage, UUID> {
    @Modifying
    @Query(value = """
        INSERT INTO relay_message (
            event_id, source, destination, aggregate_type, aggregate_id,
            event_type, payload, status, attempt_count, available_at,
            version, received_at, updated_at
        ) VALUES (
            :eventId, :source, :destination, :aggregateType, :aggregateId,
            :eventType, :payload, 'PENDING', 0, :availableAt,
            0, statement_timestamp(), statement_timestamp()
        )
        ON CONFLICT (event_id) DO NOTHING
        """, nativeQuery = true)
    int insertIfAbsent(
            @Param("eventId") UUID eventId,
            @Param("source") String source,
            @Param("destination") String destination,
            @Param("aggregateType") String aggregateType,
            @Param("aggregateId") UUID aggregateId,
            @Param("eventType") String eventType,
            @Param("payload") String payload,
            @Param("availableAt") Instant availableAt
    );
}