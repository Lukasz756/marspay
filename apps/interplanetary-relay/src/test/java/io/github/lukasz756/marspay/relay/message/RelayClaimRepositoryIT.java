package io.github.lukasz756.marspay.relay.message;

import liquibase.integration.spring.SpringLiquibase;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
class RelayClaimRepositoryIT {

    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final String WORKER_A = "worker-a";
    private static final String WORKER_B = "worker-b";

    @Container
    private static final PostgreSQLContainer POSTGRES =
            new PostgreSQLContainer("postgres:16");

    private static JdbcTemplate jdbc;
    private static RelayClaimRepository repository;
    private static TransactionTemplate transaction;

    @BeforeAll
    static void migrateDatabase() throws Exception {
        var dataSource = new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());

        var liquibase = new SpringLiquibase();
        liquibase.setDataSource(dataSource);
        liquibase.setChangeLog("classpath:/db/changelog/db.changelog-master.yaml");
        liquibase.afterPropertiesSet();

        jdbc = new JdbcTemplate(dataSource);
        repository = new RelayClaimRepository(new NamedParameterJdbcTemplate(dataSource));
        transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    @BeforeEach
    void cleanDatabase() {
        jdbc.update("DELETE FROM relay_message");
    }

    @Test
    void claimsOnlyReadyMessagesAndDoesNotTakeAnActiveLease() {
        UUID ready = insertPending(-60, 0);
        UUID future = insertPending(3600, 0);

        ClaimedRelayMessage claim = repository.claimNext(WORKER_A, LEASE).orElseThrow();

        assertThat(claim.message().eventId()).isEqualTo(ready);
        assertThat(claim.message().payloadJson()).isEqualTo("{}");
        assertThat(row(ready)).containsEntry("status", "PROCESSING")
                .containsEntry("locked_by", WORKER_A)
                .containsEntry("claim_token", claim.claimToken())
                .containsEntry("attempt_count", 0);
        assertThat(repository.claimNext(WORKER_B, LEASE)).isEmpty();
        assertThat(row(future)).containsEntry("status", "PENDING");
    }

    @Test
    void skipsARecordLockedByAnotherTransaction() {
        UUID first = insertPending(-120, 0);
        UUID second = insertPending(-60, 0);

        transaction.executeWithoutResult(status -> {
            ClaimedRelayMessage firstClaim =
                    repository.claimNext(WORKER_A, LEASE).orElseThrow();
            assertThat(firstClaim.message().eventId()).isEqualTo(first);

            try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
                var otherClaim = executor.submit(() -> {
                    jdbc.execute("SET statement_timeout = '2s'");
                    return transaction.execute(otherStatus -> {
                        jdbc.execute("SET LOCAL statement_timeout = '2s'");
                        return repository.claimNext(WORKER_B, LEASE).orElseThrow();
                    });
                });

                assertThat(otherClaim.get(5, TimeUnit.SECONDS).message().eventId())
                        .isEqualTo(second);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError(exception);
            } catch (java.util.concurrent.ExecutionException
                     | java.util.concurrent.TimeoutException exception) {
                throw new AssertionError(exception);
            }
        });
    }

    @Test
    void rejectsExpiredClaimAndIssuesANewTokenOnTakeover() {
        UUID eventId = insertPending(-60, 0);
        var expired = repository.claimNext(WORKER_A, LEASE).orElseThrow();
        jdbc.update("""
                UPDATE relay_message
                SET locked_until = statement_timestamp() - interval '1 second'
                WHERE event_id = ?
                """, eventId);

        assertThat(repository.markDelivered(eventId, WORKER_A, expired.claimToken()))
                .isFalse();

        var current = repository.claimNext(WORKER_A, LEASE).orElseThrow();
        assertThat(current.message().eventId()).isEqualTo(eventId);
        assertThat(current.claimToken()).isNotEqualTo(expired.claimToken());
        assertThat(repository.markDelivered(eventId, WORKER_A, expired.claimToken()))
                .isFalse();
        assertThat(repository.recordFailedAttempt(
                eventId, WORKER_A, expired.claimToken(), "timeout", 30L, 5))
                .isFalse();
        assertThat(repository.markDelivered(eventId, WORKER_B, current.claimToken()))
                .isFalse();
        assertThat(row(eventId)).containsEntry("attempt_count", 0);

        assertThat(repository.markDelivered(eventId, WORKER_A, current.claimToken()))
                .isTrue();
        assertThat(row(eventId)).containsEntry("status", "DELIVERED")
                .containsEntry("attempt_count", 1)
                .doesNotContainEntry("delivered_at", null);
        assertLeaseCleared(eventId);
    }

    @Test
    void schedulesRetryAfterTransportFailure() {
        UUID eventId = insertPending(-60, 0);
        var claim = repository.claimNext(WORKER_A, LEASE).orElseThrow();

        assertThat(repository.recordFailedAttempt(
                eventId, WORKER_A, claim.claimToken(), "timeout", 30L, 5))
                .isTrue();

        assertThat(row(eventId)).containsEntry("status", "PENDING")
                .containsEntry("attempt_count", 1)
                .containsEntry("last_error", "timeout");
        assertThat(jdbc.queryForObject("""
                SELECT available_at = updated_at + interval '30 seconds'
                FROM relay_message WHERE event_id = ?
                """, Boolean.class, eventId)).isTrue();
        assertLeaseCleared(eventId);
    }

    @Test
    void marksFifthFailedAttemptAsTerminal() {
        UUID eventId = insertPending(-60, 4);
        var claim = repository.claimNext(WORKER_A, LEASE).orElseThrow();

        assertThat(repository.recordFailedAttempt(
                eventId, WORKER_A, claim.claimToken(), "timeout", 30L, 5))
                .isTrue();

        assertThat(row(eventId)).containsEntry("status", "FAILED")
                .containsEntry("attempt_count", 5)
                .containsEntry("last_error", "timeout");
        assertLeaseCleared(eventId);
        assertThat(repository.claimNext(WORKER_B, LEASE)).isEmpty();
    }

    private UUID insertPending(int availableInSeconds, int attemptCount) {
        UUID eventId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO relay_message (
                    event_id, source, destination, aggregate_type, aggregate_id,
                    event_type, payload, status, attempt_count, available_at,
                    version, received_at, updated_at
                ) VALUES (
                    ?, 'MARS_PAYMENT_NODE', 'EARTH_PAYMENT_SERVICE', 'PAYMENT', ?,
                    'PAYMENT_CREATED', '{}', 'PENDING', ?,
                    statement_timestamp() + make_interval(secs => CAST(? AS double precision)),
                    0, statement_timestamp(), statement_timestamp()
                )
                """, eventId, UUID.randomUUID(), attemptCount, availableInSeconds);
        return eventId;
    }

    private java.util.Map<String, Object> row(UUID eventId) {
        return jdbc.queryForMap("SELECT * FROM relay_message WHERE event_id = ?", eventId);
    }

    private void assertLeaseCleared(UUID eventId) {
        assertThat(row(eventId)).containsEntry("locked_by", null)
                .containsEntry("locked_until", null)
                .containsEntry("claim_token", null);
    }
}