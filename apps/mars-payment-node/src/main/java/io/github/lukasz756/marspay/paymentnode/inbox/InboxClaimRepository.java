package io.github.lukasz756.marspay.paymentnode.inbox;


import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
class InboxClaimRepository {

    private static final String CLAIM_NEXT = """
            WITH candidate AS (
                SELECT event_id
                FROM inbox_event
                WHERE (status = 'PENDING' AND available_at <= statement_timestamp())
                   OR (status = 'PROCESSING' AND locked_until <= statement_timestamp())
                ORDER BY available_at, received_at, event_id
                LIMIT 1
                FOR UPDATE SKIP LOCKED
            )
            UPDATE inbox_event AS event
            SET status = 'PROCESSING',
                locked_by = :workerId,
                locked_until = statement_timestamp()
                    + make_interval(secs => CAST(:leaseSeconds AS double precision)),
                claim_token = :claimToken,
                updated_at = statement_timestamp(),
                version = event.version + 1
            FROM candidate
            WHERE event.event_id = candidate.event_id
            RETURNING event.event_id, event.locked_by, event.claim_token
            """;

    private final NamedParameterJdbcTemplate jdbc;

    InboxClaimRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Optional<InboxClaim> claimNext(String workerId, Duration lease) {
        if (workerId == null || workerId.isBlank() || workerId.length() > 100) {
            throw new IllegalArgumentException("Invalid inbox worker id");
        }
        if (lease == null || lease.compareTo(Duration.ofSeconds(1)) < 0
                || lease.getNano() != 0) {
            throw new IllegalArgumentException(
                    "Inbox lease must be a positive number of whole seconds");
        }

        var parameters = Map.of(
                "workerId", workerId,
                "leaseSeconds", lease.toSeconds(),
                "claimToken", UUID.randomUUID()
        );

        return jdbc.query(CLAIM_NEXT, parameters, (rs, rowNum) -> new InboxClaim(
                rs.getObject("event_id", UUID.class),
                rs.getString("locked_by"),
                rs.getObject("claim_token", UUID.class)
        )).stream().findFirst();
    }
}