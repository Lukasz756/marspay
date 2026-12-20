package io.github.lukasz756.marspay.paymentnode.outbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class OutboxPublisherPropertiesTest {

    private static final String PREFIX = "marspay.outbox.publisher.";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(PublisherConfiguration.class)
            .withPropertyValues(
                    PREFIX + "fixed-delay=1500ms",
                    PREFIX + "lease-duration=37500ms",
                    PREFIX + "retry-delay=11500ms",
                    PREFIX + "batch-size=3",
                    PREFIX + "max-attempts=4"
            );

    @Test
    void bindsAllPublisherSettings() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(OutboxPublisherProperties.class);
            assertThat(context.getBean(OutboxPublisherProperties.class))
                    .isEqualTo(new OutboxPublisherProperties(
                            Duration.ofMillis(1500), Duration.ofMillis(37500),
                            Duration.ofMillis(11500), 3, 4
                    ));
        });
    }

    @ParameterizedTest
    @CsvSource({
            "fixed-delay, 0s, fixed-delay must be greater than zero",
            "fixed-delay, -1s, fixed-delay must be greater than zero",
            "lease-duration, 0s, lease-duration must be greater than zero",
            "lease-duration, -1s, lease-duration must be greater than zero",
            "retry-delay, 0s, retry-delay must be greater than zero",
            "retry-delay, -1s, retry-delay must be greater than zero",
            "batch-size, 0, batchSize",
            "max-attempts, 0, maxAttempts"
    })
    void rejectsInvalidPublisherSettings(String property, String value, String error) {
        contextRunner.withPropertyValues(PREFIX + property + "=" + value).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining(error);
        });
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(OutboxPublisherProperties.class)
    static class PublisherConfiguration {
    }
}
