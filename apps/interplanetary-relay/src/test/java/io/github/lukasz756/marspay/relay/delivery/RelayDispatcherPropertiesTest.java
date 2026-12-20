package io.github.lukasz756.marspay.relay.delivery;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class RelayDispatcherPropertiesTest {

    private static final String PREFIX = "marspay.relay.dispatcher.";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(DispatcherConfiguration.class)
            .withPropertyValues(
                    PREFIX + "fixed-delay=1500ms",
                    PREFIX + "lease-duration=37s",
                    PREFIX + "retry-delay=11s",
                    PREFIX + "max-records-per-run=3",
                    PREFIX + "max-attempts=4"
            );

    @Test
    void bindsAllDispatcherSettings() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(RelayDispatcherProperties.class);
            assertThat(context.getBean(RelayDispatcherProperties.class))
                    .isEqualTo(new RelayDispatcherProperties(
                            Duration.ofMillis(1500), Duration.ofSeconds(37),
                            Duration.ofSeconds(11), 3, 4
                    ));
        });
    }

    @ParameterizedTest
    @CsvSource({
            "fixed-delay, 0s, fixed-delay must be greater than zero",
            "fixed-delay, -1s, fixed-delay must be greater than zero",
            "lease-duration, 0s, lease-duration must be greater than zero",
            "lease-duration, -1s, lease-duration must be greater than zero",
            "lease-duration, 1500ms, lease-duration must be a whole number of seconds",
            "retry-delay, 0s, retry-delay must be greater than zero",
            "retry-delay, -1s, retry-delay must be greater than zero",
            "retry-delay, 1500ms, retry-delay must be a whole number of seconds",
            "max-records-per-run, 0, maxRecordsPerRun",
            "max-attempts, 0, maxAttempts"
    })
    void rejectsInvalidDispatcherSettings(String property, String value, String error) {
        contextRunner.withPropertyValues(PREFIX + property + "=" + value).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining(error);
        });
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(RelayDispatcherProperties.class)
    static class DispatcherConfiguration {
    }
}
