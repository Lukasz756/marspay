package io.github.lukasz756.marspay.relay.message;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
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

@Testcontainers
@SpringBootTest(properties = {
        "marspay.relay.delivery-delay=1h",
        "marspay.relay.destinations[0].name=EARTH_PAYMENT_SERVICE",
        "marspay.relay.destinations[0].url=http://localhost:9999/events"
})
class RelayReceiveConcurrencyIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16");

    @Autowired
    private RelayMessageService service;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void concurrentSubmissionsStoreOneMessageAndAcknowledgeTheDuplicate() throws Exception {
        var request = new RelayMessageRequest(
                UUID.randomUUID(),
                "PAYMENT",
                UUID.randomUUID(),
                "PAYMENT_CREATED",
                objectMapper.readTree("""
                        {"amount":100,"currency":"PLN"}
                        """)
        );

        var transaction = new TransactionTemplate(transactionManager);
        var secondConnection = new CompletableFuture<Integer>();
        var duplicate = new CompletableFuture<RelayReceiveResult>();

        try (var executor = Executors.newSingleThreadExecutor()) {
            RelayReceiveResult first = transaction.execute(status -> {
                RelayReceiveResult result = receive(request);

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

            RelayReceiveResult second = duplicate.get(10, TimeUnit.SECONDS);

            assertThat(first).isEqualTo(new RelayReceiveResult(request.eventId(), false));
            assertThat(second).isEqualTo(new RelayReceiveResult(request.eventId(), true));
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM relay_message WHERE event_id = ?",
                    Long.class, request.eventId()
            )).isEqualTo(1L);
        }
    }

    private RelayReceiveResult receive(RelayMessageRequest request) {
        return service.receive("MARS_PAYMENT_NODE", "EARTH_PAYMENT_SERVICE", request);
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