package io.github.lukasz756.marspay.paymentnode.inbox;

import java.util.UUID;

public record InboxClaim(UUID eventId, String workerId, UUID claimToken) {
}
