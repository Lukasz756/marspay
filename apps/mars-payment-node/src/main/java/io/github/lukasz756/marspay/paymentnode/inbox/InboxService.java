package io.github.lukasz756.marspay.paymentnode.inbox;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

@Service
public class InboxService {

    private final InboxEventRepository inboxEventRepository;
    private final ObjectMapper objectMapper;
    private final PaymentInboxEventHandler paymentInboxEventHandler;
    private final InboxClaimRepository claimRepository;

    InboxService(
            InboxEventRepository inboxEventRepository,
            ObjectMapper objectMapper,
            PaymentInboxEventHandler paymentInboxEventHandler,
            InboxClaimRepository claimRepository
    ) {
        this.inboxEventRepository = inboxEventRepository;
        this.objectMapper = objectMapper;
        this.paymentInboxEventHandler = paymentInboxEventHandler;
        this.claimRepository = claimRepository;
    }

    @Transactional
    public InboxReceiveResult receive(IncomingEventRequest request) {
        try {
            String payloadJson = objectMapper.writeValueAsString(request.payload());
            InboxEvent event = InboxEvent.pending(
                    request.eventId(), request.source(), request.aggregateType(),
                    request.aggregateId(), request.eventType(), payloadJson
            );

            int inserted = inboxEventRepository.insertIfAbsent(
                    event.getEventId(), event.getSource(), event.getAggregateType(),
                    event.getAggregateId(), event.getEventType(), event.getPayload(),
                    event.getAvailableAt()
            );

            if (inserted == 1) {
                return new InboxReceiveResult(event.getEventId(), false);
            }

            InboxEvent existing = inboxEventRepository.findById(event.getEventId())
                    .orElseThrow(() -> new IllegalStateException(
                            "Conflicting inbox event disappeared: " + event.getEventId()));

            boolean sameEvent = existing.getSource().equals(event.getSource())
                    && existing.getAggregateType().equals(event.getAggregateType())
                    && existing.getAggregateId().equals(event.getAggregateId())
                    && existing.getEventType().equals(event.getEventType())
                    && objectMapper.readTree(existing.getPayload()).equals(request.payload());

            if (!sameEvent) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Event id already used for a different inbox message"
                );
            }

            return new InboxReceiveResult(event.getEventId(), true);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Cannot read or write inbox event payload", exception);
        }
    }

    @Transactional
    public Optional<InboxClaim> claimNext(String workerId, Duration lease) {
        return claimRepository.claimNext(workerId, lease);
    }

    @Transactional
    public boolean processClaim(InboxClaim claim) {
        var owned = findOwnedForUpdate(claim);
        if (owned.isEmpty()) {
            return false;
        }

        InboxEvent event = owned.orElseThrow();
        paymentInboxEventHandler.handle(event);
        event.markProcessed(Instant.now());
        return true;
    }

    @Transactional
    public boolean recordFailedAttempt(
            InboxClaim claim,
            String error,
            Instant nextAttemptAt,
            int maxAttempts
    ) {
        var owned = findOwnedForUpdate(claim);
        if (owned.isEmpty()) {
            return false;
        }

        owned.orElseThrow().recordFailedAttempt(error, nextAttemptAt, maxAttempts);
        return true;
    }

    private Optional<InboxEvent> findOwnedForUpdate(InboxClaim claim) {
        return inboxEventRepository.findOwnedForUpdate(
                claim.eventId(), claim.workerId(), claim.claimToken());
    }
}