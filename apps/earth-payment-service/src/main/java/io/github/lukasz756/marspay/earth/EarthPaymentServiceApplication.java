package io.github.lukasz756.marspay.earth;

import io.github.lukasz756.marspay.earth.inbox.InboxProcessorProperties;
import io.github.lukasz756.marspay.earth.outbox.OutboxPublisherProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
@EnableConfigurationProperties({InboxProcessorProperties.class, OutboxPublisherProperties.class})
public class EarthPaymentServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(EarthPaymentServiceApplication.class, args);
    }
}
