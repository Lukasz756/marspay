package io.github.lukasz756.marspay.relay.delivery;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@Validated
@ConfigurationProperties(prefix = "marspay.relay.dispatcher")
public record RelayDispatcherProperties(
        @NotNull Duration fixedDelay,
        @NotNull Duration leaseDuration,
        @NotNull Duration retryDelay,
        @Positive int maxRecordsPerRun,
        @Positive int maxAttempts
) {

    public RelayDispatcherProperties {
        requirePositive(fixedDelay, "fixed-delay");
        requirePositiveWholeSeconds(leaseDuration, "lease-duration");
        requirePositiveWholeSeconds(retryDelay, "retry-delay");
    }

    private static void requirePositiveWholeSeconds(Duration value, String property) {
        requirePositive(value, property);
        if (value.getNano() != 0) {
            throw new IllegalArgumentException(property + " must be a whole number of seconds");
        }
    }

    private static void requirePositive(Duration value, String property) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(
                    property + " must be greater than zero"
            );
        }
    }
}
