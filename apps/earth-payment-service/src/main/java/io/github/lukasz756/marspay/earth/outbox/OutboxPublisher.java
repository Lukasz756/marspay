package io.github.lukasz756.marspay.earth.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
@Profile("local")
public class OutboxPublisher {

    private static final Logger logger = LoggerFactory.getLogger(OutboxPublisher.class);

    private final String workerId = UUID.randomUUID().toString();
    private final OutboxService outboxService;
    private final OutboxTransport outboxTransport;
    private final OutboxPublisherProperties properties;

    public OutboxPublisher(
            OutboxService outboxService,
            OutboxTransport outboxTransport,
            OutboxPublisherProperties properties
    ) {
        this.outboxService = outboxService;
        this.outboxTransport = outboxTransport;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${marspay.outbox.publisher.fixed-delay}")
    public void publishReadyEvents() {
        for (int i = 0; i < properties.maxRecordsPerRun(); i++) {
            var next = outboxService.claimNext(workerId, properties.leaseDuration());
            if (next.isEmpty()) {
                return;
            }

            publish(next.orElseThrow());
        }
    }



    private void publish(ClaimedOutboxMessage claim) {
        OutboxMessage message = claim.message();

        try {
            outboxTransport.publish(message);
        } catch (RuntimeException exception) {
            logger.warn("Failed to publish outbox event: eventId={}", message.eventId(), exception);

            boolean recorded = outboxService.recordFailedAttempt(
                    claim, errorMessage(exception), properties.retryDelay().toSeconds(), properties.maxAttempts());
            if (!recorded) {
                logger.warn("Outbox claim lost before recording failure: eventId={}", message.eventId());
            }
            return;
        }

        if (!outboxService.markPublished(claim)) {
            logger.warn("Outbox claim lost before marking publication: eventId={}", message.eventId());
        }
    }

    private String errorMessage(RuntimeException exception) {
        String message = exception.getMessage();

        if (message == null || message.isBlank()) {
            return exception.getClass()
                    .getSimpleName();
        }

        return exception.getClass()
                .getSimpleName() + ": " + message;
    }
}
