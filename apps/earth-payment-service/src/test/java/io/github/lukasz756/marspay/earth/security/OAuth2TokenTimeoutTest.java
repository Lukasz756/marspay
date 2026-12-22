package io.github.lukasz756.marspay.earth.security;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.oauth2.client.InMemoryOAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class OAuth2TokenTimeoutTest {

    private final OAuth2HttpProperties properties = new OAuth2HttpProperties(
            Duration.ofMillis(750), Duration.ofMillis(500)
    );

    private HttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void obtainsAndCachesAccessTokenUsingClientCredentials() {
        var requests = new AtomicInteger();
        var authorization = new AtomicReference<String>();
        var body = new AtomicReference<String>();
        server.createContext("/token", exchange -> {
            requests.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, """
                    {"access_token":"relay-token","token_type":"Bearer","expires_in":3600,"scope":"relay.submit"}
                    """);
        });
        server.start();

        var manager = manager();
        var first = manager.authorize(request());
        var second = manager.authorize(request());

        assertThat(first.getAccessToken().getTokenValue()).isEqualTo("relay-token");
        assertThat(second.getAccessToken().getTokenValue()).isEqualTo("relay-token");
        assertThat(requests).hasValue(1);
        assertThat(authorization.get()).isEqualTo("Basic " + Base64.getEncoder()
                .encodeToString("earth-payment-service:secret".getBytes(StandardCharsets.UTF_8)));
        assertThat(body.get()).contains("grant_type=client_credentials", "scope=relay.submit");
    }

    @Test
    void preservesOAuthErrorResponseHandling() {
        server.createContext("/token", exchange -> respond(exchange, 400, """
                {"error":"invalid_client","error_description":"invalid credentials"}
                """));
        server.start();

        assertThatThrownBy(() -> manager().authorize(request()))
                .isInstanceOfSatisfying(OAuth2AuthorizationException.class, exception ->
                        assertThat(exception.getError().getErrorCode()).isEqualTo("invalid_client"));
    }

    @Test
    void timesOutWhenTokenResponseIsDelayed() throws Exception {
        var requestReceived = new CountDownLatch(1);
        var releaseResponse = new CountDownLatch(1);
        server.createContext("/token", exchange -> {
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
            assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                    assertThatThrownBy(() -> manager().authorize(request()))
                            .isInstanceOf(OAuth2AuthorizationException.class)
                            .hasRootCauseInstanceOf(HttpTimeoutException.class));
            assertThat(requestReceived.getCount()).isZero();
        } finally {
            releaseResponse.countDown();
        }
    }

    @Test
    void configuresTheTokenJdkClientConnectionTimeout() {
        var provider = ReflectionTestUtils.getField(manager(), "authorizedClientProvider");
        var providers = (List<?>) ReflectionTestUtils.getField(provider, "authorizedClientProviders");
        var tokenClient = ReflectionTestUtils.getField(providers.getFirst(), "accessTokenResponseClient");
        var restClient = ReflectionTestUtils.getField(tokenClient, "restClient");
        var factory = ReflectionTestUtils.getField(restClient, "clientRequestFactory");
        assertThat(factory).isInstanceOf(JdkClientHttpRequestFactory.class);
        var httpClient = (HttpClient) ReflectionTestUtils.getField(factory, "httpClient");
        assertThat(httpClient.connectTimeout()).contains(properties.connectTimeout());
    }

    private OAuth2AuthorizedClientManager manager() {
        var registration = ClientRegistration.withRegistrationId("relay-client")
                .clientId("earth-payment-service")
                .clientSecret("secret")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .scope("relay.submit")
                .tokenUri("http://127.0.0.1:" + server.getAddress().getPort() + "/token")
                .build();
        var registrations = new InMemoryClientRegistrationRepository(registration);
        var service = new InMemoryOAuth2AuthorizedClientService(registrations);
        return new OAuth2ClientConfiguration().authorizedClientManager(registrations, service, properties);
    }

    private OAuth2AuthorizeRequest request() {
        return OAuth2AuthorizeRequest.withClientRegistrationId("relay-client")
                .principal("relay-worker")
                .build();
    }

    private void respond(HttpExchange exchange, int status, String json) throws IOException {
        try (exchange) {
            var bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }
}
