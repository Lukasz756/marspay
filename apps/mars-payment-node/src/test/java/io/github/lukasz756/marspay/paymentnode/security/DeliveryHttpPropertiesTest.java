package io.github.lukasz756.marspay.paymentnode.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class DeliveryHttpPropertiesTest {

    private static final String PREFIX = "marspay.http.delivery.";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(DeliveryConfiguration.class)
            .withPropertyValues(PREFIX + "connect-timeout=1500ms", PREFIX + "read-timeout=7s");

    @Test
    void bindsDeliveryTimeouts() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(DeliveryHttpProperties.class);
            assertThat(context.getBean(DeliveryHttpProperties.class))
                    .isEqualTo(new DeliveryHttpProperties(Duration.ofMillis(1500), Duration.ofSeconds(7)));
        });
    }

    @ParameterizedTest
    @CsvSource({
            "connect-timeout, 0ms",
            "connect-timeout, -1s",
            "connect-timeout, 500us",
            "read-timeout, 0ms",
            "read-timeout, -1s",
            "read-timeout, 500us"
    })
    void rejectsUnsupportedTimeouts(String property, String value) {
        contextRunner.withPropertyValues(PREFIX + property + "=" + value).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure())
                    .hasStackTraceContaining(property + " must be at least one millisecond");
        });
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties(DeliveryHttpProperties.class)
    static class DeliveryConfiguration {
    }
}
