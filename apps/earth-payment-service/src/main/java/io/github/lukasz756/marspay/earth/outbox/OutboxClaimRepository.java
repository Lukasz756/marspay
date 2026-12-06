package io.github.lukasz756.marspay.earth.outbox;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
class OutboxClaimRepository {

    private static final String CLAIM_NEXT = """
            WITH candidate AS (
                SELECT id
                FROM outbox_event
                WHERE (status = 'PENDING' AND available_at <= statement_timestamp())
                   OR (status = 'PROCESSING' AND locked_until <= statement_timestamp())
                ORDER BY available_at, created_at, id
                LIMIT 1
                FOR UPDATE SKIP LOCKED
            )
            UPDATE outbox_event AS event
            SET status = 'PROCESSING',
                locked_by = :workerId,
                locked_until = statement_timestamp()
                    + make_interval(secs => CAST(:leaseSeconds AS double precision)),
                claim_token = :claimToken,
                updated_at = statement_timestamp(),
                version = event.version + 1
            FROM candidate
            WHERE event.id = candidate.id
            RETURNING event.id, event.aggregate_type, event.aggregate_id,
                      event.event_type, event.payload, event.created_at,
                      event.locked_by, event.claim_token
            """;

    private static final String OWNED_CLAIM = """
            WHERE id = :eventId
              AND status = 'PROCESSING'
              AND locked_by = :workerId
              AND claim_token = :claimToken
              AND locked_until > statement_timestamp()
            """;

    private static final String MARK_PUBLISHED = """
            UPDATE outbox_event
            SET status = 'PUBLISHED',
                published_at = statement_timestamp(),
                attempt_count = attempt_count + 1,
                last_error = NULL,
                locked_by = NULL,
                locked_until = NULL,
                claim_token = NULL,
                updated_at = statement_timestamp(),
                version = version + 1
            """ + OWNED_CLAIM;

    private static final String RECORD_FAILED_ATTEMPT = """
            UPDATE outbox_event
            SET status = CASE
                    WHEN attempt_count + 1 >= :maxAttempts THEN 'FAILED'
                    ELSE 'PENDING'
                END,
                available_at = CASE
                    WHEN attempt_count + 1 >= :maxAttempts THEN available_at
                    ELSE statement_timestamp()
                        + make_interval(secs => CAST(:retrySeconds AS double precision))
                END,
                attempt_count = attempt_count + 1,
                last_error = :error,
                locked_by = NULL,
                locked_until = NULL,
                claim_token = NULL,
                updated_at = statement_timestamp(),
                version = version + 1
            """ + OWNED_CLAIM;

    boolean markPublished(ClaimedOutboxMessage claim) {
        return jdbc.update(MARK_PUBLISHED, Map.of(
                "eventId", claim.message().eventId(),
                "workerId", claim.workerId(),
                "claimToken", claim.claimToken()
        )) == 1;
    }

    boolean recordFailedAttempt(
            ClaimedOutboxMessage claim, String error, long retrySeconds, int maxAttempts
    ) {
        if (error == null || error.isBlank()) {
            throw new IllegalArgumentException("Outbox error must not be blank");
        }
        if (retrySeconds < 0 || maxAttempts <= 0) {
            throw new IllegalArgumentException("Invalid outbox retry settings");
        }

        return jdbc.update(RECORD_FAILED_ATTEMPT, Map.of(
                "eventId", claim.message().eventId(),
                "workerId", claim.workerId(),
                "claimToken", claim.claimToken(),
                "error", error.trim(),
                "retrySeconds", retrySeconds,
                "maxAttempts", maxAttempts
        )) == 1;
    }

    private final NamedParameterJdbcTemplate jdbc;

    OutboxClaimRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<ClaimedOutboxMessage> claimNext(String workerId, Duration lease) {
        if (workerId == null || workerId.isBlank() || workerId.length() > 100) {
            throw new IllegalArgumentException("Invalid outbox worker id");
        }
        if (lease == null || lease.compareTo(Duration.ofSeconds(1)) < 0
                || lease.getNano() != 0) {
            throw new IllegalArgumentException(
                    "Outbox lease must be a positive number of whole seconds");
        }

        var parameters = Map.of(
                "workerId", workerId,
                "leaseSeconds", lease.toSeconds(),
                "claimToken", UUID.randomUUID()
        );

        return jdbc.query(CLAIM_NEXT, parameters, (rs, rowNum) -> {
            var message = new OutboxMessage(
                    rs.getObject("id", UUID.class),
                    OutboxAggregateType.valueOf(rs.getString("aggregate_type")),
                    rs.getObject("aggregate_id", UUID.class),
                    OutboxEventType.valueOf(rs.getString("event_type")),
                    rs.getString("payload"),
                    rs.getObject("created_at", OffsetDateTime.class).toInstant()
            );

            return new ClaimedOutboxMessage(
                    message,
                    rs.getString("locked_by"),
                    rs.getObject("claim_token", UUID.class)
            );
        }).stream().findFirst();
    }
}