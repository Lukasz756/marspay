package io.github.lukasz756.marspay.paymentnode.outbox;

import java.util.UUID;

record ClaimedOutboxMessage(
        OutboxMessage message,
        UUID claimToken
) {
}