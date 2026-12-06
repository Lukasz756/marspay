package io.github.lukasz756.marspay.paymentnode.inbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Component
public class InboxProcessor {

    private static final Logger logger = LoggerFactory.getLogger(InboxProcessor.class);

    private static final int MAX_EVENTS_PER_RUN = 50;
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final int MAX_ATTEMPTS = 5;
    private static final Duration RETRY_DELAY = Duration.ofSeconds(30);

    private final String workerId = UUID.randomUUID().toString();

    private final InboxService inboxService;


    public InboxProcessor(InboxService inboxService) {
        this.inboxService = inboxService;
    }

    @Scheduled(fixedDelayString = "${marspay.inbox.processor.fixed-delay-ms:5000}")
    public void processReadyEvents() {
        for (int i = 0; i < MAX_EVENTS_PER_RUN; i++) {
            var next = inboxService.claimNext(workerId, LEASE);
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
                    Instant.now().plus(RETRY_DELAY),
                    MAX_ATTEMPTS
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