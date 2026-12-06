package io.github.lukasz756.marspay.earth.outbox;

import java.util.UUID;

record ClaimedOutboxMessage(
        OutboxMessage message,
        String workerId,
        UUID claimToken
) {
}