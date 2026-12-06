package io.github.lukasz756.marspay.relay.message;

import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
class RelayClaimRepository {

    private static final String CLAIM_NEXT = """
            WITH candidate AS (
                SELECT event_id
                FROM relay_message
                WHERE (status = 'PENDING' AND available_at <= statement_timestamp())
                   OR (status = 'PROCESSING' AND locked_until <= statement_timestamp())
                ORDER BY available_at, received_at, event_id
                LIMIT 1
                FOR UPDATE SKIP LOCKED
            )
            UPDATE relay_message AS message
            SET status = 'PROCESSING',
                locked_by = :workerId,
                locked_until = statement_timestamp()
                    + make_interval(secs => CAST(:leaseSeconds AS double precision)),
                claim_token = :claimToken,
                updated_at = statement_timestamp(),
                version = message.version + 1
            FROM candidate
            WHERE message.event_id = candidate.event_id
            RETURNING message.event_id, message.source, message.destination,
                      message.aggregate_type, message.aggregate_id,
                      message.event_type, message.payload, message.received_at,
                      message.claim_token
            """;

    private final NamedParameterJdbcTemplate jdbc;

    RelayClaimRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<ClaimedRelayMessage> claimNext(String workerId, Duration lease) {
        if (workerId == null || workerId.isBlank() || workerId.length() > 100) {
            throw new IllegalArgumentException("Invalid relay worker id");
        }
        if (lease == null || lease.compareTo(Duration.ofSeconds(1)) < 0
                || lease.getNano() != 0) {
            throw new IllegalArgumentException(
                    "Relay lease must be a positive number of whole seconds");
        }

        var parameters = Map.of(
                "workerId", workerId,
                "leaseSeconds", lease.toSeconds(),
                "claimToken", UUID.randomUUID()
        );

        return jdbc.query(CLAIM_NEXT, parameters, (rs, rowNum) -> {
            var message = new RelayDeliveryMessage(
                    rs.getObject("event_id", UUID.class),
                    rs.getString("source"),
                    rs.getString("destination"),
                    rs.getString("aggregate_type"),
                    rs.getObject("aggregate_id", UUID.class),
                    rs.getString("event_type"),
                    rs.getString("payload"),
                    rs.getObject("received_at", OffsetDateTime.class).toInstant()
            );

            return new ClaimedRelayMessage(
                    message,
                    rs.getObject("claim_token", UUID.class)
            );
        }).stream().findFirst();
    }

    private static final String OWNED_CLAIM = """
        WHERE event_id = :eventId
          AND status = 'PROCESSING'
          AND locked_by = :workerId
          AND claim_token = :claimToken
          AND locked_until > statement_timestamp()
        """;

    private static final String MARK_DELIVERED = """
        UPDATE relay_message
        SET status = 'DELIVERED',
            attempt_count = attempt_count + 1,
            delivered_at = statement_timestamp(),
            last_error = NULL,
            locked_by = NULL,
            locked_until = NULL,
            claim_token = NULL,
            updated_at = statement_timestamp(),
            version = version + 1
        """ + OWNED_CLAIM;

    private static final String RECORD_FAILED_ATTEMPT = """
        UPDATE relay_message
        SET status = CASE
                WHEN attempt_count + 1 >= :maxAttempts THEN 'FAILED'
                ELSE 'PENDING'
            END,
            attempt_count = attempt_count + 1,
            available_at = CASE
                WHEN attempt_count + 1 >= :maxAttempts THEN available_at
                ELSE statement_timestamp()
                    + make_interval(secs => CAST(:retrySeconds AS double precision))
            END,
            last_error = :error,
            locked_by = NULL,
            locked_until = NULL,
            claim_token = NULL,
            updated_at = statement_timestamp(),
            version = version + 1
        """ + OWNED_CLAIM;

    boolean markDelivered(UUID eventId, String workerId, UUID claimToken) {
        return jdbc.update(MARK_DELIVERED, Map.of(
                "eventId", eventId,
                "workerId", workerId,
                "claimToken", claimToken
        )) == 1;
    }

    boolean recordFailedAttempt(
            UUID eventId,
            String workerId,
            UUID claimToken,
            String error,
            long retrySeconds,
            int maxAttempts
    ) {
        return jdbc.update(RECORD_FAILED_ATTEMPT, Map.of(
                "eventId", eventId,
                "workerId", workerId,
                "claimToken", claimToken,
                "error", error,
                "retrySeconds", retrySeconds,
                "maxAttempts", maxAttempts
        )) == 1;
    }
}