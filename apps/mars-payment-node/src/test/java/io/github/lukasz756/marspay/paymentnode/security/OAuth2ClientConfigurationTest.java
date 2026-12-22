package io.github.lukasz756.marspay.paymentnode.security;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.mock;

class OAuth2ClientConfigurationTest {

    private final DeliveryHttpProperties properties = new DeliveryHttpProperties(
            Duration.ofMillis(750), Duration.ofMillis(500)
    );

    @Test
    void configuresTheJdkClientConnectionTimeout() {
        var client = deliveryClient();
        var factory = ReflectionTestUtils.getField(client, "clientRequestFactory");
        assertThat(factory).isInstanceOf(JdkClientHttpRequestFactory.class);
        var httpClient = (HttpClient) ReflectionTestUtils.getField(factory, "httpClient");
        assertThat(httpClient.connectTimeout()).contains(properties.connectTimeout());
    }

    @Test
    void timesOutWhenDeliveryResponseIsDelayed() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requestReceived = new CountDownLatch(1);
        var releaseResponse = new CountDownLatch(1);
        server.createContext("/delivery", exchange -> {
            requestReceived.countDown();
            try {
                releaseResponse.await(15, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.start();

        try {
            var client = deliveryClient();
            var url = "http://127.0.0.1:" + server.getAddress().getPort() + "/delivery";
            assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                    assertThatThrownBy(() -> client.get().uri(url).retrieve().toBodilessEntity())
                            .isInstanceOf(ResourceAccessException.class)
                            .hasCauseInstanceOf(HttpTimeoutException.class));
            assertThat(requestReceived.getCount()).isZero();
        } finally {
            releaseResponse.countDown();
            server.stop(0);
        }
    }

    private RestClient deliveryClient() {
        return new OAuth2ClientConfiguration().relayRestClient(
                RestClient.builder(), mock(OAuth2AuthorizedClientManager.class),
                mock(OAuth2AuthorizedClientService.class), properties
        );
    }
}
