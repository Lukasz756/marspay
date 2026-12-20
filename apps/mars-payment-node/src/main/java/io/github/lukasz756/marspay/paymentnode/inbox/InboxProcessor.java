package io.github.lukasz756.marspay.paymentnode.inbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

@Component
public class InboxProcessor {

    private static final Logger logger = LoggerFactory.getLogger(InboxProcessor.class);

    private final String workerId = UUID.randomUUID().toString();

    private final InboxService inboxService;
    private final InboxProcessorProperties properties;

    public InboxProcessor(InboxService inboxService, InboxProcessorProperties properties) {
        this.inboxService = inboxService;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${marspay.inbox.processor.fixed-delay}")
    public void processReadyEvents() {
        for (int i = 0; i < properties.maxRecordsPerRun(); i++) {
            var next = inboxService.claimNext(workerId, properties.leaseDuration());
            if (next.isEmpty()) {
                return;
            }

            process(next.orElseThrow());
        }
    }

    private void process(InboxClaim claim) {
        try {
            if (!inboxService.processClaim(claim)) {
                logger.warn("Inbox claim lost before processing: eventId={}", claim.eventId());
            }
        } catch (RuntimeException exception) {
            logger.warn("Failed to process inbox event: eventId={}", claim.eventId(), exception);

            boolean recorded = inboxService.recordFailedAttempt(
                    claim,
                    errorMessage(exception),
                    Instant.now().plus(properties.retryDelay()),
                    properties.maxAttempts()
            );

            if (!recorded) {
                logger.warn("Inbox claim lost before recording failure: eventId={}", claim.eventId());
            }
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
