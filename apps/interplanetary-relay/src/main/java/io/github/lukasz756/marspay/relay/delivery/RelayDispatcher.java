package io.github.lukasz756.marspay.relay.delivery;

import io.github.lukasz756.marspay.relay.message.ClaimedRelayMessage;
import io.github.lukasz756.marspay.relay.message.RelayDeliveryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class RelayDispatcher {
    private static final Logger logger = LoggerFactory.getLogger(RelayDispatcher.class);

    private final String workerId = UUID.randomUUID().toString();
    private final RelayDeliveryService relayDeliveryService;
    private final RelayTransport relayTransport;
    private final RelayDispatcherProperties properties;

    public RelayDispatcher(
            RelayDeliveryService relayDeliveryService,
            RelayTransport relayTransport,
            RelayDispatcherProperties properties
    ) {
        this.relayDeliveryService = relayDeliveryService;
        this.relayTransport = relayTransport;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${marspay.relay.dispatcher.fixed-delay}")
    public void dispatchReadyMessages() {
        for (int processed = 0; processed < properties.maxRecordsPerRun(); processed++) {
            var next = relayDeliveryService.claimNext(workerId, properties.leaseDuration());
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
                    properties.retryDelay().toSeconds(), properties.maxAttempts())) {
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
