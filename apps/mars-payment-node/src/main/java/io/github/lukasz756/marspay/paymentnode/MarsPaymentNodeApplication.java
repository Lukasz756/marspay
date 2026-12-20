package io.github.lukasz756.marspay.paymentnode;

import io.github.lukasz756.marspay.paymentnode.inbox.InboxProcessorProperties;
import io.github.lukasz756.marspay.paymentnode.outbox.OutboxPublisherProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;


@SpringBootApplication
@EnableConfigurationProperties({InboxProcessorProperties.class, OutboxPublisherProperties.class})
@EnableScheduling
public class MarsPaymentNodeApplication {

    public static void main(String[] args) {
        SpringApplication.run(MarsPaymentNodeApplication.class, args);
    }
}
