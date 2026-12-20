package io.github.lukasz756.marspay.paymentnode.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
@Profile("local")
public class OutboxPublisher {

    private static final Logger logger =
            LoggerFactory.getLogger(OutboxPublisher.class);

    private final String workerId =
            "mars-payment-node-" + UUID.randomUUID();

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
        Instant now = Instant.now();

        List<ClaimedOutboxMessage> claimedMessages =
                outboxService.claimReadyEvents(
                        now,
                        now.plus(properties.leaseDuration()),
                        workerId,
                        properties.batchSize()
                );

        for (ClaimedOutboxMessage claimedMessage : claimedMessages) {
            publish(claimedMessage);
        }
    }

    private void publish(ClaimedOutboxMessage claimedMessage) {
        OutboxMessage message = claimedMessage.message();
        UUID claimToken = claimedMessage.claimToken();

        try {
            outboxTransport.publish(message);
        } catch (RuntimeException exception) {
            logger.warn(
                    "Failed to publish outbox event: eventId={}",
                    message.eventId(),
                    exception
            );

            recordFailedAttempt(message, claimToken, exception);
            return;
        }

        try {
            outboxService.markPublished(
                    message.eventId(),
                    claimToken,
                    Instant.now()
            );
        } catch (RuntimeException exception) {
            logger.error(
                    "Published outbox event could not be acknowledged: " +
                            "eventId={}",
                    message.eventId(),
                    exception
            );
        }
    }

    private void recordFailedAttempt(
            OutboxMessage message,
            UUID claimToken,
            RuntimeException publishingException
    ) {
        try {
            outboxService.recordFailedAttempt(
                    message.eventId(),
                    claimToken,
                    errorMessage(publishingException),
                    Instant.now().plus(properties.retryDelay()),
                    properties.maxAttempts()
            );
        } catch (RuntimeException exception) {
            logger.error(
                    "Failed outbox attempt could not be recorded: eventId={}",
                    message.eventId(),
                    exception
            );
        }
    }

    private String errorMessage(RuntimeException exception) {
        String message = exception.getMessage();

        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }

        return exception.getClass().getSimpleName() + ": " + message;
    }
}
