package io.github.lukasz756.marspay.earth.outbox;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@SpringBootTest
class OutboxClaimRepositoryIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16");

    @Autowired
    private OutboxClaimRepository claims;

    @Autowired
    private OutboxEventRepository events;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void clearTestOutbox() {
        events.deleteAllInBatch();
    }

    @Test
    void secondPublisherClaimsAnotherEventWhileFirstTransactionIsOpen() {
        UUID paymentId = UUID.randomUUID();
        var authorized = OutboxEvent.pendingPayment(
                paymentId, OutboxEventType.PAYMENT_AUTHORIZED, "{}");
        var captured = OutboxEvent.pendingPayment(
                paymentId, OutboxEventType.PAYMENT_CAPTURED, "{}");

        var saved = events.saveAllAndFlush(List.of(authorized, captured));
        var lease = Duration.ofMinutes(2);

        var firstTransaction = new TransactionTemplate(transactionManager);
        var secondTransaction = new TransactionTemplate(transactionManager);
        secondTransaction.setPropagationBehavior(
                TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        firstTransaction.executeWithoutResult(firstStatus -> {
            var first = claims.claimNext("earth-a", lease).orElseThrow();

            secondTransaction.executeWithoutResult(secondStatus -> {
                jdbc.execute("SET LOCAL lock_timeout = '2s'");

                var second = claims.claimNext("earth-b", lease).orElseThrow();

                assertThat(first.workerId()).isEqualTo("earth-a");
                assertThat(second.workerId()).isEqualTo("earth-b");
                assertThat(first.message().aggregateId()).isEqualTo(paymentId);
                assertThat(second.message().aggregateId()).isEqualTo(paymentId);
                assertThat(first.claimToken()).isNotEqualTo(second.claimToken());

                assertThat(List.of(first.message().eventId(), second.message().eventId()))
                        .containsExactlyInAnyOrder(saved.get(0).getId(), saved.get(1).getId());
            });
        });

        assertThat(claims.claimNext("earth-c", lease)).isEmpty();
    }

    @Test
    void rejectsOldTokenAfterSameWorkerReclaimsEvent() {
        var event = events.saveAndFlush(OutboxEvent.pendingPayment(
                UUID.randomUUID(), OutboxEventType.PAYMENT_AUTHORIZED, "{}"));
        UUID eventId = event.getId();
        var lease = Duration.ofMinutes(2);

        var old = claims.claimNext("earth-a", lease).orElseThrow();
        assertThat(old.message().eventId()).isEqualTo(eventId);

        jdbc.update("""
            UPDATE outbox_event
            SET locked_until = statement_timestamp() - interval '1 second'
            WHERE id = ?
            """, eventId);

        var current = claims.claimNext("earth-a", lease).orElseThrow();
        assertThat(current.message().eventId()).isEqualTo(eventId);
        assertThat(current.claimToken()).isNotEqualTo(old.claimToken());

        assertThat(claims.markPublished(old)).isFalse();
        assertThat(claims.recordFailedAttempt(old, "late failure", 30L, 5)).isFalse();
        assertThat(claims.markPublished(current)).isTrue();
        assertThat(claims.markPublished(current)).isFalse();

        assertThat(jdbc.queryForObject("""
            SELECT status = 'PUBLISHED'
                AND published_at IS NOT NULL
                AND attempt_count = 1
                AND last_error IS NULL
                AND locked_by IS NULL
                AND locked_until IS NULL
                AND claim_token IS NULL
            FROM outbox_event WHERE id = ?
            """, Boolean.class, eventId)).isTrue();
    }

    @Autowired
    private OutboxService outboxService;

    @Test
    void publisherRetriesTransportFailureAndStopsAtTheConfiguredAttemptLimit() {
        var event = events.saveAndFlush(OutboxEvent.pendingPayment(
                UUID.randomUUID(), OutboxEventType.PAYMENT_AUTHORIZED, "{}"));
        UUID eventId = event.getId();

        var sentIds = new java.util.ArrayList<UUID>();
        OutboxTransport failingTransport = message -> {
            sentIds.add(message.eventId());
            throw new IllegalStateException("relay unavailable");
        };
        var properties = new OutboxPublisherProperties(
                Duration.ofSeconds(2), Duration.ofSeconds(37), Duration.ofSeconds(11), 3, 4
        );
        var publisher = new OutboxPublisher(outboxService, failingTransport, properties);

        for (int attempt = 1; attempt < properties.maxAttempts(); attempt++) {
            publisher.publishReadyEvents();

            assertThat(jdbc.queryForObject("""
                SELECT status = 'PENDING'
                    AND attempt_count = ?
                    AND available_at = updated_at + make_interval(secs => CAST(? AS double precision))
                    AND last_error = 'IllegalStateException: relay unavailable'
                    AND claim_token IS NULL
                FROM outbox_event WHERE id = ?
                """, Boolean.class, attempt, properties.retryDelay().toSeconds(), eventId)).isTrue();

            jdbc.update("""
                UPDATE outbox_event
                SET available_at = statement_timestamp() - interval '1 second'
                WHERE id = ?
                """, eventId);
        }

        publisher.publishReadyEvents();
        publisher.publishReadyEvents();

        assertThat(sentIds).hasSize(properties.maxAttempts()).containsOnly(eventId);
        assertThat(jdbc.queryForObject("""
            SELECT status = 'FAILED'
                AND attempt_count = ?
                AND published_at IS NULL
                AND last_error = 'IllegalStateException: relay unavailable'
                AND locked_by IS NULL
                AND locked_until IS NULL
                AND claim_token IS NULL
            FROM outbox_event WHERE id = ?
            """, Boolean.class, properties.maxAttempts(), eventId)).isTrue();
    }
}
