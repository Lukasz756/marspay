package io.github.lukasz756.marspay.paymentnode.outbox;

import io.github.lukasz756.marspay.paymentnode.security.DeliveryHttpProperties;
import io.github.lukasz756.marspay.paymentnode.security.OAuth2HttpProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

class DeliveryLeaseValidatorTest {

    private static final String WORKER_PREFIX = "marspay.outbox.publisher.";

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withUserConfiguration(LeaseTestConfiguration.class, DeliveryLeaseValidator.class)
            .withPropertyValues(
                    WORKER_PREFIX + "fixed-delay=5s",
                    WORKER_PREFIX + "lease-duration=2m",
                    WORKER_PREFIX + "retry-delay=30s",
                    WORKER_PREFIX + "batch-size=5",
                    WORKER_PREFIX + "max-attempts=5",
                    "marspay.http.delivery.connect-timeout=2s",
                    "marspay.http.delivery.read-timeout=5s",
                    "marspay.http.oauth2.connect-timeout=2s",
                    "marspay.http.oauth2.read-timeout=3s"
            );

    @Test
    void acceptsLeaseWithSufficientBudget() {
        contextRunner.run(context -> assertThat(context).hasSingleBean(DeliveryLeaseValidator.class));
    }

    @Test
    void rejectsLeaseAtTheEstimatedBudget() {
        contextRunner.withPropertyValues(WORKER_PREFIX + "lease-duration=80s")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining(WORKER_PREFIX + "lease-duration must exceed");
                });
    }

    @Test
    void rejectsLeaseWhenBatchSizeIsIncreased() {
        contextRunner.withPropertyValues(WORKER_PREFIX + "batch-size=8")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining(WORKER_PREFIX + "lease-duration must exceed");
                });
    }

    @Test
    void rejectsLeaseWhenTimeoutIsIncreased() {
        contextRunner.withPropertyValues("marspay.http.delivery.read-timeout=20s")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining(WORKER_PREFIX + "lease-duration must exceed");
                });
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableConfigurationProperties({
            OutboxPublisherProperties.class,
            DeliveryHttpProperties.class,
            OAuth2HttpProperties.class
    })
    static class LeaseTestConfiguration {
    }
}
