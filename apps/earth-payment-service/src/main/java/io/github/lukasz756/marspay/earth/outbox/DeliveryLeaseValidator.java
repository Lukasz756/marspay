package io.github.lukasz756.marspay.earth.outbox;

import io.github.lukasz756.marspay.earth.security.DeliveryHttpProperties;
import io.github.lukasz756.marspay.earth.security.OAuth2HttpProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
class DeliveryLeaseValidator {

    private static final Duration DATABASE_BUDGET_PER_RECORD = Duration.ofSeconds(2);
    private static final Duration SAFETY_MARGIN = Duration.ofSeconds(10);

    DeliveryLeaseValidator(OutboxPublisherProperties publisher,
                           DeliveryHttpProperties delivery,
                           OAuth2HttpProperties oauth2) {
        Duration perRecordBudget = delivery.connectTimeout()
                .plus(delivery.readTimeout())
                .plus(oauth2.connectTimeout())
                .plus(oauth2.readTimeout())
                .plus(DATABASE_BUDGET_PER_RECORD);
        Duration estimatedBudget = perRecordBudget
                .plus(SAFETY_MARGIN);

        if (publisher.leaseDuration().compareTo(estimatedBudget) <= 0) {
            throw new IllegalArgumentException(
                    "marspay.outbox.publisher.lease-duration must exceed the estimated delivery budget "
                            + estimatedBudget
            );
        }
    }
}
