package io.github.lukasz756.marspay.paymentnode.outbox;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

@Repository
class OutboxClaimRepository {

    private static final String CLAIM_READY_EVENTS_SQL = """
            WITH candidates AS (
                SELECT event.id
                FROM outbox_event event
                WHERE (
                    event.status = 'PENDING'
                    AND event.available_at <= :now
                )
                OR (
                    event.status = 'PROCESSING'
                    AND event.locked_until <= :now
                )
                ORDER BY
                    CASE
                        WHEN event.status = 'PENDING'
                            THEN event.available_at
                        ELSE event.locked_until
                    END,
                    event.created_at
                FOR UPDATE SKIP LOCKED
                LIMIT :batchSize
            )
            UPDATE outbox_event event
            SET status = 'PROCESSING',
                locked_by = :workerId,
                locked_until = :lockedUntil,
                claim_token = gen_random_uuid(),
                updated_at = :now,
                version = event.version + 1
            FROM candidates
            WHERE event.id = candidates.id
            RETURNING
                event.id,
                event.aggregate_type,
                event.aggregate_id,
                event.event_type,
                event.payload,
                event.created_at,
                event.claim_token
            """;

    private final JdbcClient jdbcClient;

    OutboxClaimRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    List<ClaimedOutboxMessage> claimReadyEvents(
            Instant now,
            Instant lockedUntil,
            String workerId,
            int batchSize
    ) {
        OffsetDateTime nowWithOffset =
                OffsetDateTime.ofInstant(now, ZoneOffset.UTC);

        OffsetDateTime lockedUntilWithOffset =
                OffsetDateTime.ofInstant(lockedUntil, ZoneOffset.UTC);

        return jdbcClient.sql(CLAIM_READY_EVENTS_SQL)
                .param("now", nowWithOffset)
                .param("lockedUntil", lockedUntilWithOffset)
                .param("workerId", workerId)
                .param("batchSize", batchSize)
                .query((resultSet, rowNumber) -> {
                    OutboxMessage message = new OutboxMessage(
                            resultSet.getObject("id", UUID.class),
                            OutboxAggregateType.valueOf(
                                    resultSet.getString("aggregate_type")
                            ),
                            resultSet.getObject("aggregate_id", UUID.class),
                            OutboxEventType.valueOf(
                                    resultSet.getString("event_type")
                            ),
                            resultSet.getString("payload"),
                            resultSet.getObject(
                                    "created_at",
                                    OffsetDateTime.class
                            ).toInstant()
                    );

                    return new ClaimedOutboxMessage(
                            message,
                            resultSet.getObject("claim_token", UUID.class)
                    );
                })
                .list();
    }
}