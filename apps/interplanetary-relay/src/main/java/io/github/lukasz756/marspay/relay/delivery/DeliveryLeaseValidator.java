package io.github.lukasz756.marspay.relay.delivery;

import io.github.lukasz756.marspay.relay.security.DeliveryHttpProperties;
import io.github.lukasz756.marspay.relay.security.OAuth2HttpProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
class DeliveryLeaseValidator {

    private static final Duration DATABASE_BUDGET_PER_RECORD = Duration.ofSeconds(2);
    private static final Duration SAFETY_MARGIN = Duration.ofSeconds(10);

    DeliveryLeaseValidator(RelayDispatcherProperties dispatcher,
                           DeliveryHttpProperties delivery,
                           OAuth2HttpProperties oauth2) {
        Duration perRecordBudget = delivery.connectTimeout()
                .plus(delivery.readTimeout())
                .plus(oauth2.connectTimeout())
                .plus(oauth2.readTimeout())
                .plus(DATABASE_BUDGET_PER_RECORD);
        Duration estimatedBudget = perRecordBudget
                .plus(SAFETY_MARGIN);

        if (dispatcher.leaseDuration().compareTo(estimatedBudget) <= 0) {
            throw new IllegalArgumentException(
                    "marspay.relay.dispatcher.lease-duration must exceed the estimated delivery budget "
                            + estimatedBudget
            );
        }
    }
}
