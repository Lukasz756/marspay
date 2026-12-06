package io.github.lukasz756.marspay.earth.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;

@Component
@Profile("local")
public class OutboxPublisher {

    private static final Logger logger = LoggerFactory.getLogger(OutboxPublisher.class);

    private static final Duration RETRY_DELAY = Duration.ofSeconds(30);
    private static final int MAX_EVENTS_PER_RUN = 50;
    private static final int MAX_ATTEMPTS = 5;
    private static final long RETRY_DELAY_SECONDS = 30;
    private static final Duration LEASE = Duration.ofMinutes(2);

    private final String workerId = UUID.randomUUID().toString();
    private final OutboxService outboxService;
    private final OutboxTransport outboxTransport;

    public OutboxPublisher(OutboxService outboxService, OutboxTransport outboxTransport) {
        this.outboxService = outboxService;
        this.outboxTransport = outboxTransport;
    }

    @Scheduled(fixedDelayString = "${marspay.outbox.publisher.fixed-delay-ms:5000}")
    public void publishReadyEvents() {
        for (int i = 0; i < MAX_EVENTS_PER_RUN; i++) {
            var next = outboxService.claimNext(workerId, LEASE);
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
                    claim, errorMessage(exception), RETRY_DELAY_SECONDS, MAX_ATTEMPTS);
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