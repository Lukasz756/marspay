package io.github.lukasz756.marspay.earth.inbox;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@SpringBootTest
class InboxProcessingIT {

    private static final InboxProcessorProperties PROCESSOR_PROPERTIES = new InboxProcessorProperties(
            Duration.ofSeconds(2), Duration.ofSeconds(37), Duration.ofMillis(11500), 3, 4
    );

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16");

    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;

    @Autowired
    private InboxService service;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @MockitoBean
    private InboxProcessor inboxProcessor;


    @Test
    void onlyCurrentClaimCanProduceAnAuthorizationResult() {
        UUID eventId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        Duration lease = Duration.ofMinutes(2);

        var payload = new PaymentCommandPayload(
                1, paymentId, UUID.randomUUID(), UUID.randomUUID(),
                100, "MCR", "claim-takeover-ok", "AUTHORIZATION_PENDING",
                Instant.parse("2035-01-10T12:00:00Z")
        );
        var request = new IncomingEventRequest(
                eventId, "MARS_PAYMENT_NODE", "PAYMENT", paymentId,
                "PAYMENT_AUTHORIZATION_REQUESTED", objectMapper.valueToTree(payload)
        );

        assertThat(service.receive(request)).isEqualTo(new InboxReceiveResult(eventId, false));

        InboxClaim first = service.claimNext("earth-a", lease).orElseThrow();
        assertThat(first.eventId()).isEqualTo(eventId);

        jdbc.update("""
                UPDATE inbox_event
                SET locked_until = statement_timestamp() - interval '1 second'
                WHERE event_id = ?
                """, eventId);

        InboxClaim current = service.claimNext("earth-b", lease).orElseThrow();
        assertThat(current.eventId()).isEqualTo(eventId);
        assertThat(current.claimToken()).isNotEqualTo(first.claimToken());

        assertThat(service.processClaim(first)).isFalse();
        assertThat(service.recordFailedAttempt(
                first, "late failure", Instant.now().plusSeconds(30), 5
        )).isFalse();
        assertThat(resultTypes(paymentId)).isEmpty();

        assertThat(service.processClaim(current)).isTrue();
        assertThat(service.processClaim(current)).isFalse();

        assertThat(resultTypes(paymentId)).containsExactly("PAYMENT_AUTHORIZED");
        assertThat(jdbc.queryForObject("""
                SELECT status = 'PROCESSED'
                    AND processed_at IS NOT NULL
                    AND attempt_count = 1
                    AND locked_by IS NULL
                    AND locked_until IS NULL
                    AND claim_token IS NULL
                FROM inbox_event
                WHERE event_id = ?
                """, Boolean.class, eventId)).isTrue();
    }

    @Test
    void rollsBackAuthorizationResultAndInboxCompletionTogether() {
        UUID eventId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();

        var payload = new PaymentCommandPayload(
                1, paymentId, UUID.randomUUID(), UUID.randomUUID(),
                100, "MCR", "rollback-ok", "AUTHORIZATION_PENDING",
                Instant.parse("2035-01-10T12:00:00Z")
        );
        var request = new IncomingEventRequest(
                eventId, "MARS_PAYMENT_NODE", "PAYMENT", paymentId,
                "PAYMENT_AUTHORIZATION_REQUESTED", objectMapper.valueToTree(payload)
        );

        service.receive(request);
        InboxClaim claim = service.claimNext("earth-a", Duration.ofMinutes(2)).orElseThrow();
        assertThat(claim.eventId()).isEqualTo(eventId);

        var transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            assertThat(service.processClaim(claim)).isTrue();

            entityManager.flush();

            assertThat(resultTypes(paymentId)).containsExactly("PAYMENT_AUTHORIZED");
            assertThat(inboxStatus(eventId)).isEqualTo("PROCESSED");
            status.setRollbackOnly();
        });

        assertThat(resultTypes(paymentId)).isEmpty();
        assertThat(inboxStatus(eventId)).isEqualTo("PROCESSING");

        assertThat(service.processClaim(claim)).isTrue();
        assertThat(resultTypes(paymentId)).containsExactly("PAYMENT_AUTHORIZED");
        assertThat(inboxStatus(eventId)).isEqualTo("PROCESSED");
    }

    @Test
    void retriesTemporaryFailureAndProducesOneAuthorizationResult() {
        var request = authorizationRequest("timeout-once");
        UUID eventId = request.eventId();
        UUID paymentId = request.aggregateId();
        var processor = new InboxProcessor(service, PROCESSOR_PROPERTIES);

        service.receive(request);
        processor.processReadyEvents();

        assertThat(inboxStatus(eventId)).isEqualTo("PENDING");
        assertThat(attemptCount(eventId)).isEqualTo(1);
        assertThat(resultTypes(paymentId)).isEmpty();

        assertThat(jdbc.queryForObject("""
                SELECT available_at > statement_timestamp()
                    AND last_error LIKE '%Simulated one-time processor timeout%'
                    AND locked_by IS NULL
                    AND locked_until IS NULL
                    AND claim_token IS NULL
                FROM inbox_event
                WHERE event_id = ?
                """, Boolean.class, eventId)).isTrue();

        makeRetryReady(eventId);
        processor.processReadyEvents();

        assertThat(inboxStatus(eventId)).isEqualTo("PROCESSED");
        assertThat(attemptCount(eventId)).isEqualTo(2);
        assertThat(resultTypes(paymentId)).containsExactly("PAYMENT_AUTHORIZED");
    }

    @Test
    void stopsRetryingAtTheConfiguredAttemptLimit() {
        var request = authorizationRequest("processor-down");
        UUID eventId = request.eventId();
        var processor = new InboxProcessor(service, PROCESSOR_PROPERTIES);

        service.receive(request);

        for (int attempt = 1; attempt < PROCESSOR_PROPERTIES.maxAttempts(); attempt++) {
            processor.processReadyEvents();

            assertThat(inboxStatus(eventId)).isEqualTo("PENDING");
            assertThat(attemptCount(eventId)).isEqualTo(attempt);
            makeRetryReady(eventId);
        }

        processor.processReadyEvents();

        assertThat(inboxStatus(eventId)).isEqualTo("FAILED");
        assertThat(attemptCount(eventId)).isEqualTo(PROCESSOR_PROPERTIES.maxAttempts());
        assertThat(resultTypes(request.aggregateId())).isEmpty();

        processor.processReadyEvents();

        assertThat(inboxStatus(eventId)).isEqualTo("FAILED");
        assertThat(attemptCount(eventId)).isEqualTo(PROCESSOR_PROPERTIES.maxAttempts());
        assertThat(resultTypes(request.aggregateId())).isEmpty();
    }

    private IncomingEventRequest authorizationRequest(String reference) {
        UUID paymentId = UUID.randomUUID();
        var payload = new PaymentCommandPayload(
                1, paymentId, UUID.randomUUID(), UUID.randomUUID(),
                100, "MCR", reference, "AUTHORIZATION_PENDING",
                Instant.parse("2035-01-10T12:00:00Z")
        );

        return new IncomingEventRequest(
                UUID.randomUUID(), "MARS_PAYMENT_NODE", "PAYMENT", paymentId,
                "PAYMENT_AUTHORIZATION_REQUESTED", objectMapper.valueToTree(payload)
        );
    }

    private int attemptCount(UUID eventId) {
        return jdbc.queryForObject("""
                SELECT attempt_count FROM inbox_event WHERE event_id = ?
                """, Integer.class, eventId);
    }

    private void makeRetryReady(UUID eventId) {
        int updated = jdbc.update("""
                UPDATE inbox_event
                SET available_at = statement_timestamp() - interval '1 second'
                WHERE event_id = ? AND status = 'PENDING'
                """, eventId);
        assertThat(updated).isEqualTo(1);
    }

    private String inboxStatus(UUID eventId) {
        return jdbc.queryForObject("""
                SELECT status FROM inbox_event WHERE event_id = ?
                """, String.class, eventId);
    }

    private java.util.List<String> resultTypes(UUID paymentId) {
        return jdbc.queryForList("""
                SELECT event_type
                FROM outbox_event
                WHERE aggregate_id = ?
                """, String.class, paymentId);
    }
}
