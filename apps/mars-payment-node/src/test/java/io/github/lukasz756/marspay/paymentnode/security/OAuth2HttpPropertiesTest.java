package io.github.lukasz756.marspay.paymentnode.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class OAuth2HttpPropertiesTest {

    private static final String PREFIX = "marspay.http.oauth2.";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(OAuth2Configuration.class)
            .withPropertyValues(PREFIX + "connect-timeout=1500ms", PREFIX + "read-timeout=7s");

    @Test
    void bindsOAuth2Timeouts() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(OAuth2HttpProperties.class);
            assertThat(context.getBean(OAuth2HttpProperties.class))
                    .isEqualTo(new OAuth2HttpProperties(Duration.ofMillis(1500), Duration.ofSeconds(7)));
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
    @EnableConfigurationProperties(OAuth2HttpProperties.class)
    static class OAuth2Configuration {
    }
}
