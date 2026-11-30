package io.github.lukasz756.marspay.paymentnode.outbox;

import io.github.lukasz756.marspay.paymentnode.payment.Payment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class OutboxService {

    private final OutboxClaimRepository outboxClaimRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;

    OutboxService(
            OutboxClaimRepository outboxClaimRepository,
            OutboxEventRepository outboxEventRepository,
            ObjectMapper objectMapper
    ) {
        this.outboxClaimRepository = outboxClaimRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordPaymentEvent(Payment payment, OutboxEventType eventType) {
        PaymentEventPayload payload = PaymentEventPayload.from(payment);

        try {
            String payloadJson = objectMapper.writeValueAsString(payload);

            OutboxEvent event = OutboxEvent.pendingPayment(payment.getId(), eventType, payloadJson);

            outboxEventRepository.save(event);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Cannot serialize payment outbox event", exception);
        }
    }

    @Transactional
    public List<ClaimedOutboxMessage> claimReadyEvents(
            Instant now,
            Instant lockedUntil,
            String workerId,
            int batchSize
    ) {
        if (now == null) {
            throw new IllegalArgumentException("Current time must not be null");
        }

        if (lockedUntil == null || !lockedUntil.isAfter(now)) {
            throw new IllegalArgumentException(
                    "Lock expiration must be after current time"
            );
        }

        if (workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("Worker id must not be blank");
        }

        if (workerId.length() > 100) {
            throw new IllegalArgumentException(
                    "Worker id must not exceed 100 characters"
            );
        }

        if (batchSize <= 0) {
            throw new IllegalArgumentException(
                    "Batch size must be greater than 0"
            );
        }

        return outboxClaimRepository.claimReadyEvents(
                now,
                lockedUntil,
                workerId,
                batchSize
        );
    }

    @Transactional
    public void markPublished(
            UUID eventId,
            UUID claimToken,
            Instant publishedAt
    ) {
        OutboxEvent event = findEvent(eventId);
        event.markPublished(claimToken, publishedAt);
    }

    @Transactional
    public void recordFailedAttempt(
            UUID eventId,
            UUID claimToken,
            String error,
            Instant nextAttemptAt,
            int maxAttempts
    ) {
        OutboxEvent event = findEvent(eventId);

        event.recordFailedAttempt(
                claimToken,
                error,
                nextAttemptAt,
                maxAttempts
        );
    }

    private OutboxEvent findEvent(UUID eventId) {
        return outboxEventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalStateException("Outbox event not " +
                                                                     "found: " + eventId));
    }
}