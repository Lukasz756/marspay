package io.github.lukasz756.marspay.paymentnode.security;

import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

@Validated
@ConfigurationProperties(prefix = "marspay.http.oauth2")
public record OAuth2HttpProperties(
        @NotNull Duration connectTimeout,
        @NotNull Duration readTimeout
) {
    public OAuth2HttpProperties {
        requirePositiveMilliseconds(connectTimeout, "connect-timeout");
        requirePositiveMilliseconds(readTimeout, "read-timeout");
    }

    private static void requirePositiveMilliseconds(Duration value, String property) {
        if (value == null || value.compareTo(Duration.ofMillis(1)) < 0) {
            throw new IllegalArgumentException(property + " must be at least one millisecond");
        }
    }
}
