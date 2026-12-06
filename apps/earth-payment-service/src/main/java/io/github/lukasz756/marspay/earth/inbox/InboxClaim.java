package io.github.lukasz756.marspay.earth.inbox;

import java.util.UUID;

record InboxClaim(UUID eventId, String workerId, UUID claimToken) {
}