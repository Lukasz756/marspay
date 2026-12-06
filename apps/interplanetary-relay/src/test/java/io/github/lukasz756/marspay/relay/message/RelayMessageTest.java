package io.github.lukasz756.marspay.relay.message;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class RelayMessageTest {

    @Test
    void createsPendingMessage() {
        RelayMessage message = pendingMessage();

        assertThat(message.getStatus())
                .isEqualTo(RelayMessageStatus.PENDING);

        assertThat(message.getAttemptCount()).isZero();
        assertThat(message.getDeliveredAt()).isNull();
        assertThat(message.getLastError()).isNull();
    }


    private RelayMessage pendingMessage() {
        return RelayMessage.pending(
                UUID.randomUUID(),
                "MARS_PAYMENT_NODE",
                "EARTH_PAYMENT_SERVICE",
                "PAYMENT",
                UUID.randomUUID(),
                "PAYMENT_CREATED",
                """
                {
                  "schemaVersion": 1
                }
                """,
                Instant.parse("2035-01-10T12:00:00Z")
        );
    }
}