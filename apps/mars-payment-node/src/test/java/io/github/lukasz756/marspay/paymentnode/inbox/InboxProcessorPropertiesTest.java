package io.github.lukasz756.marspay.paymentnode.inbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class InboxProcessorPropertiesTest {

    private static final String PREFIX = "marspay.inbox.processor.";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(ProcessorConfiguration.class)
            .withPropertyValues(
                    PREFIX + "fixed-delay=1500ms",
                    PREFIX + "lease-duration=37s",
                    PREFIX + "retry-delay=11500ms",
                    PREFIX + "max-records-per-run=3",
                    PREFIX + "max-attempts=4"
            );

    @Test
    void bindsAllProcessorSettings() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(InboxProcessorProperties.class);
            assertThat(context.getBean(InboxProcessorProperties.class))
                    .isEqualTo(new InboxProcessorProperties(
                            Duration.ofMillis(1500), Duration.ofSeconds(37),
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
            "lease-duration, 1500ms, lease-duration must be a whole number of seconds",
            "retry-delay, 0s, retry-delay must be greater than zero",
            "retry-delay, -1s, retry-delay must be greater than zero",
            "max-records-per-run, 0, maxRecordsPerRun",
            "max-attempts, 0, maxAttempts"
    })
    void rejectsInvalidProcessorSettings(String property, String value, String error) {
        contextRunner.withPropertyValues(PREFIX + property + "=" + value).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).hasStackTraceContaining(error);
        });
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(InboxProcessorProperties.class)
    static class ProcessorConfiguration {
    }
}
