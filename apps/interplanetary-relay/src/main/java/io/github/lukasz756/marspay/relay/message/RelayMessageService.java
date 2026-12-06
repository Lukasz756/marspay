package io.github.lukasz756.marspay.relay.message;

import io.github.lukasz756.marspay.relay.delivery.RelayProperties;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;

@Service
public class RelayMessageService {

    private final RelayMessageRepository relayMessageRepository;
    private final ObjectMapper objectMapper;
    private final RelayProperties relayProperties;

    RelayMessageService(RelayMessageRepository relayMessageRepository, ObjectMapper objectMapper,
                        RelayProperties relayProperties) {
        this.relayMessageRepository = relayMessageRepository;
        this.objectMapper = objectMapper;
        this.relayProperties = relayProperties;
    }

    @Transactional
    public RelayReceiveResult receive(
            String source,
            String destination,
            RelayMessageRequest request
    ) {

        try {
            String payloadJson = objectMapper.writeValueAsString(request.payload());

            Instant availableAt = Instant.now()
                    .plus(relayProperties.deliveryDelay());

            RelayMessage message = RelayMessage.pending(
                    request.eventId(),
                    source,
                    destination,
                    request.aggregateType(),
                    request.aggregateId(),
                    request.eventType(),
                    payloadJson,
                    availableAt
            );

            int inserted = relayMessageRepository.insertIfAbsent(
                    message.getEventId(),
                    message.getSource(),
                    message.getDestination(),
                    message.getAggregateType(),
                    message.getAggregateId(),
                    message.getEventType(),
                    message.getPayload(),
                    message.getAvailableAt()
            );

            if (inserted == 1) {
                return new RelayReceiveResult(message.getEventId(), false);
            }

            RelayMessage existing = relayMessageRepository.findById(message.getEventId())
                    .orElseThrow(() -> new IllegalStateException(
                            "Conflicting relay message disappeared: " + message.getEventId()));

            boolean sameEvent = existing.getSource().equals(message.getSource())
                    && existing.getDestination().equals(message.getDestination())
                    && existing.getAggregateType().equals(message.getAggregateType())
                    && existing.getAggregateId().equals(message.getAggregateId())
                    && existing.getEventType().equals(message.getEventType())
                    && objectMapper.readTree(existing.getPayload()).equals(request.payload());

            if (!sameEvent) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Event id already used for a different relay message"
                );
            }

            return new RelayReceiveResult(message.getEventId(), true);
        } catch (JacksonException exception) {
            throw new IllegalArgumentException("Cannot serialize relay message payload", exception);
        }
    }
}