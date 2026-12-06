package io.github.lukasz756.marspay.earth.inbox;


import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

@Testcontainers
@SpringBootTest
public class InboxReceiveConcurrencyIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16");

    @Autowired
    private InboxService service;


    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private InboxProcessor inboxProcessor;

    @Test
    void concurrentSubmissionsStoreOneMessageAndAcknowledgeTheDuplicate() throws Exception {
        var request = new IncomingEventRequest(
                UUID.randomUUID(),
                "MARS_PAYMENT_NODE",
                "PAYMENT",
                UUID.randomUUID(),
                "PAYMENT_AUTHORIZATION_REQUESTED",
                objectMapper.readTree("""
                        {"amountMinor":100,"currency":"MCR"}
                        """)
        );

        var transaction = new TransactionTemplate(transactionManager);
        var secondConnection = new CompletableFuture<Integer>();
        var duplicate = new CompletableFuture<InboxReceiveResult>();

        try (var executor = Executors.newSingleThreadExecutor()) {
            InboxReceiveResult first = transaction.execute(status -> {
                InboxReceiveResult result = receive(request);

                executor.submit(() -> {
                    try {
                        var secondResult = transaction.execute(secondStatus -> {
                            jdbc.execute("SET LOCAL statement_timeout = '15s'");
                            secondConnection.complete(jdbc.queryForObject(
                                    "SELECT pg_backend_pid()", Integer.class));
                            return receive(request);
                        });
                        duplicate.complete(secondResult);
                    } catch (Throwable failure) {
                        secondConnection.completeExceptionally(failure);
                        duplicate.completeExceptionally(failure);
                    }
                });

                int secondPid = secondConnection.orTimeout(10, TimeUnit.SECONDS).join();
                awaitBlockedByCurrentTransaction(secondPid);
                return result;
            });

            InboxReceiveResult second = duplicate.get(10, TimeUnit.SECONDS);

            assertThat(first).isEqualTo(new InboxReceiveResult(request.eventId(), false));
            assertThat(second).isEqualTo(new InboxReceiveResult(request.eventId(), true));
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM inbox_event WHERE event_id = ?",
                    Long.class, request.eventId()
            )).isEqualTo(1L);
        }
    }

    @Test
    void rejectsChangedAmountAndPreservesOriginalPayload() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();

        var original = new IncomingEventRequest(
                eventId, "MARS_PAYMENT_NODE", "PAYMENT", paymentId,
                "PAYMENT_AUTHORIZATION_REQUESTED",
                objectMapper.readTree("""
                        {"amountMinor":100,"currency":"MCR"}
                        """)
        );

        var changed = new IncomingEventRequest(
                eventId, "MARS_PAYMENT_NODE", "PAYMENT", paymentId,
                "PAYMENT_AUTHORIZATION_REQUESTED",
                objectMapper.readTree("""
                        {"amountMinor":200,"currency":"MCR"}
                        """)
        );

        assertThat(receive(original)).isEqualTo(new InboxReceiveResult(eventId, false));

        assertThatExceptionOfType(ResponseStatusException.class)
                .isThrownBy(() -> receive(changed))
                .satisfies(exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

        String storedPayload = jdbc.queryForObject(
                "SELECT payload FROM inbox_event WHERE event_id = ?",
                String.class, eventId
        );
        assertThat(objectMapper.readTree(storedPayload)).isEqualTo(original.payload());
    }

    @Autowired
    private InboxClaimRepository claimRepository;

    @Test
    @org.springframework.transaction.annotation.Transactional
    void reclaimsExpiredEventWithANewToken() throws Exception {
        jdbc.update("""
            UPDATE inbox_event
            SET available_at = statement_timestamp() + interval '1 day'
            WHERE status = 'PENDING'
            """);

        UUID eventId = UUID.randomUUID();
        var request = new IncomingEventRequest(
                eventId, "MARS_PAYMENT_NODE", "PAYMENT", UUID.randomUUID(),
                "PAYMENT_AUTHORIZATION_REQUESTED",
                objectMapper.readTree("""
                    {"amountMinor":100,"currency":"MCR"}
                    """)
        );
        service.receive(request);

        var lease = Duration.ofMinutes(2);
        InboxClaim first = claimRepository.claimNext("earth-a", lease).orElseThrow();

        assertThat(first.eventId()).isEqualTo(eventId);
        assertThat(first.workerId()).isEqualTo("earth-a");
        assertThat(claimRepository.claimNext("earth-b", lease)).isEmpty();

        jdbc.update("""
            UPDATE inbox_event
            SET locked_until = statement_timestamp() - interval '1 second'
            WHERE event_id = ?
            """, eventId);

        InboxClaim second = claimRepository.claimNext("earth-b", lease).orElseThrow();

        assertThat(second.eventId()).isEqualTo(eventId);
        assertThat(second.workerId()).isEqualTo("earth-b");
        assertThat(second.claimToken()).isNotEqualTo(first.claimToken());
        assertThat(jdbc.queryForObject(
                "SELECT attempt_count FROM inbox_event WHERE event_id = ?",
                Integer.class, eventId
        )).isZero();
    }

    private InboxReceiveResult receive(IncomingEventRequest request) {
        return service.receive(request);
    }

    private void awaitBlockedByCurrentTransaction(int secondPid) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();

        while (System.nanoTime() < deadline) {
            Boolean blocked = jdbc.queryForObject(
                    "SELECT pg_backend_pid() = ANY(pg_blocking_pids(?))",
                    Boolean.class, secondPid);
            if (Boolean.TRUE.equals(blocked)) {
                return;
            }

            try {
                Thread.sleep(20);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for the second INSERT", exception);
            }
        }

        throw new AssertionError("Second connection did not wait for the first transaction");
    }
}
