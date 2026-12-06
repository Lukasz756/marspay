package io.github.lukasz756.marspay.earth.outbox;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

@Service
public class OutboxService {

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;
    private final OutboxClaimRepository claimRepository;

    OutboxService(
            OutboxEventRepository outboxEventRepository,
            ObjectMapper objectMapper,
            OutboxClaimRepository claimRepository
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.objectMapper = objectMapper;
        this.claimRepository = claimRepository;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void recordPaymentResult(UUID paymentId, OutboxEventType eventType, String reason) {
        if (paymentId == null) {
            throw new IllegalArgumentException("Payment id must not be null");
        }

        if (eventType == null) {
            throw new IllegalArgumentException("Outbox event type must not be null");
        }

        PaymentResultPayload payload = PaymentResultPayload.create(paymentId, eventType, reason);

        try {
            String payloadJson = objectMapper.writeValueAsString(payload);

            OutboxEvent event = OutboxEvent.pendingPayment(paymentId, eventType, payloadJson);

            outboxEventRepository.save(event);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Cannot serialize payment result event", exception);
        }
    }

    @Transactional
    public Optional<ClaimedOutboxMessage> claimNext(String workerId, Duration lease) {
        return claimRepository.claimNext(workerId, lease);
    }

    @Transactional
    public boolean markPublished(ClaimedOutboxMessage claim) {
        return claimRepository.markPublished(claim);
    }

    @Transactional
    public boolean recordFailedAttempt(
            ClaimedOutboxMessage claim, String error, long retrySeconds, int maxAttempts
    ) {
        return claimRepository.recordFailedAttempt(claim, error, retrySeconds, maxAttempts);
    }
}