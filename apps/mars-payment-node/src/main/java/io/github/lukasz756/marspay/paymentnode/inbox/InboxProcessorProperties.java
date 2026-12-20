package io.github.lukasz756.marspay.paymentnode.inbox;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@Validated
@ConfigurationProperties(prefix = "marspay.inbox.processor")
public record InboxProcessorProperties(
        @NotNull Duration fixedDelay,
        @NotNull Duration leaseDuration,
        @NotNull Duration retryDelay,
        @Positive int maxRecordsPerRun,
        @Positive int maxAttempts
) {

    public InboxProcessorProperties {
        requirePositive(fixedDelay, "fixed-delay");
        requirePositive(leaseDuration, "lease-duration");
        if (leaseDuration.getNano() != 0) {
            throw new IllegalArgumentException("lease-duration must be a whole number of seconds");
        }
        requirePositive(retryDelay, "retry-delay");
    }

    private static void requirePositive(Duration value, String property) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(property + " must be greater than zero");
        }
    }
}
