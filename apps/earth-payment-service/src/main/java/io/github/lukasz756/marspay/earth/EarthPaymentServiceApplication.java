package io.github.lukasz756.marspay.earth;

import io.github.lukasz756.marspay.earth.inbox.InboxProcessorProperties;
import io.github.lukasz756.marspay.earth.outbox.OutboxPublisherProperties;
import io.github.lukasz756.marspay.earth.security.DeliveryHttpProperties;
import io.github.lukasz756.marspay.earth.security.OAuth2HttpProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
@EnableConfigurationProperties({
        InboxProcessorProperties.class,
        OutboxPublisherProperties.class,
        DeliveryHttpProperties.class,
        OAuth2HttpProperties.class
})
public class EarthPaymentServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(EarthPaymentServiceApplication.class, args);
    }
}
