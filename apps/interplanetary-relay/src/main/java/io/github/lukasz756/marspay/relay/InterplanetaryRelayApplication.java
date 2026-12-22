package io.github.lukasz756.marspay.relay;

import io.github.lukasz756.marspay.relay.delivery.RelayDispatcherProperties;
import io.github.lukasz756.marspay.relay.delivery.RelayProperties;
import io.github.lukasz756.marspay.relay.security.DeliveryHttpProperties;
import io.github.lukasz756.marspay.relay.security.OAuth2HttpProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
@EnableConfigurationProperties({
        RelayProperties.class,
        RelayDispatcherProperties.class,
        DeliveryHttpProperties.class,
        OAuth2HttpProperties.class
})
public class InterplanetaryRelayApplication {

    public static void main(String[] args) {
        SpringApplication.run(InterplanetaryRelayApplication.class, args);
    }
}
