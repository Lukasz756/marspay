package io.github.lukasz756.marspay.relay.delivery;

import io.github.lukasz756.marspay.relay.message.ClaimedRelayMessage;
import io.github.lukasz756.marspay.relay.message.RelayDeliveryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;

@Component
public class RelayDispatcher {
    private static final Logger logger = LoggerFactory.getLogger(RelayDispatcher.class);

    private static final int MAX_MESSAGES_PER_RUN = 50;
    private static final int MAX_ATTEMPTS = 5;
    private static final long RETRY_DELAY_SECONDS = 30;
    private static final Duration LEASE = Duration.ofMinutes(2);

    private final String workerId = UUID.randomUUID().toString();
    private final RelayDeliveryService relayDeliveryService;
    private final RelayTransport relayTransport;

    public RelayDispatcher(
            RelayDeliveryService relayDeliveryService,
            RelayTransport relayTransport
    ) {
        this.relayDeliveryService = relayDeliveryService;
        this.relayTransport = relayTransport;
    }

    @Scheduled(fixedDelay = 5000)
    public void dispatchReadyMessages() {
        for (int processed = 0; processed < MAX_MESSAGES_PER_RUN; processed++) {
            var next = relayDeliveryService.claimNext(workerId, LEASE);
            if (next.isEmpty()) {
                return;
            }

            dispatch(next.orElseThrow());
        }
    }

    private void dispatch(ClaimedRelayMessage claim) {
        var message = claim.message();

        try {
            relayTransport.deliver(message);
        } catch (RuntimeException exception) {
            logger.warn("Failed to deliver relay message: eventId={}",
                    message.eventId(), exception);

            if (!relayDeliveryService.recordFailedAttempt(
                    workerId, claim, errorMessage(exception),
                    RETRY_DELAY_SECONDS, MAX_ATTEMPTS)) {
                logger.warn("Relay claim lost before recording failure: eventId={}",
                        message.eventId());
            }
            return;
        }

        if (!relayDeliveryService.markDelivered(workerId, claim)) {
            logger.warn("Relay claim lost before marking delivery: eventId={}",
                    message.eventId());
        }
    }

    private String errorMessage(RuntimeException exception) {
        String message = exception.getMessage();
        String exceptionType = exception.getClass().getSimpleName();

        if (message == null || message.isBlank()) {
            return exceptionType;
        }

        return exceptionType + ": " + message;
    }
}