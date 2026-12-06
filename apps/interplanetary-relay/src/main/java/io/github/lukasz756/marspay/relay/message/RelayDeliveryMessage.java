package io.github.lukasz756.marspay.relay.message;

import java.time.Instant;
import java.util.UUID;

public record RelayDeliveryMessage(UUID eventId, String source, String destination, String aggregateType,
                                   UUID aggregateId, String eventType, String payloadJson, Instant receivedAt) {
}