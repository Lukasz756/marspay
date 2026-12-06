package io.github.lukasz756.marspay.relay.message;

import io.github.lukasz756.marspay.relay.delivery.RelayProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RelayMessageServiceTest {

    private static final String SOURCE = "MARS_PAYMENT_NODE";
    private static final String DESTINATION = "EARTH_PAYMENT_SERVICE";
    private static final Duration DELIVERY_DELAY = Duration.ofSeconds(30);

    @Mock
    private RelayMessageRepository repository;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private RelayMessageService service;

    @BeforeEach
    void setUp() {
        var destination = new RelayProperties.Destination(
                DESTINATION,
                URI.create("http://earth-payment-service.test/internal/relay/events")
        );
        var properties = new RelayProperties(DELIVERY_DELAY, List.of(destination));
        service = new RelayMessageService(repository, objectMapper, properties);
    }

    @Test
    void insertsNewMessageWithDeliveryDelay() throws Exception {
        var request = request("""
                {"amount":100,"currency":"PLN"}
                """);
        givenInsertResult(request, 1);

        Instant before = Instant.now();
        var result = service.receive(SOURCE, DESTINATION, request);
        Instant after = Instant.now();

        assertThat(result.eventId()).isEqualTo(request.eventId());
        assertThat(result.duplicate()).isFalse();

        var availableAt = ArgumentCaptor.forClass(Instant.class);
        verify(repository).insertIfAbsent(
                eq(request.eventId()), eq(SOURCE), eq(DESTINATION),
                eq(request.aggregateType()), eq(request.aggregateId()),
                eq(request.eventType()),
                eq(objectMapper.writeValueAsString(request.payload())),
                availableAt.capture()
        );
        assertThat(availableAt.getValue())
                .isBetween(before.plus(DELIVERY_DELAY), after.plus(DELIVERY_DELAY));
        verifyNoMoreInteractions(repository);
    }

    @Test
    void acceptsDuplicateWhenJsonFieldsHaveDifferentOrder() throws Exception {
        var request = request("""
                {"amount":100,"currency":"PLN"}
                """);
        givenExistingMessage(request, """
                {"currency":"PLN","amount":100}
                """);

        var result = service.receive(SOURCE, DESTINATION, request);

        assertThat(result.eventId()).isEqualTo(request.eventId());
        assertThat(result.duplicate()).isTrue();
        verify(repository).findById(request.eventId());
    }

    @Test
    void returnsConflictWhenSameEventIdHasDifferentAmount() throws Exception {
        var request = request("""
                {"amount":200,"currency":"PLN"}
                """);
        givenExistingMessage(request, """
                {"amount":100,"currency":"PLN"}
                """);

        assertThatExceptionOfType(ResponseStatusException.class)
                .isThrownBy(() -> service.receive(SOURCE, DESTINATION, request))
                .satisfies(exception ->
                        assertThat(exception.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    }

    private RelayMessageRequest request(String payload) throws Exception {
        return new RelayMessageRequest(
                UUID.randomUUID(),
                "PAYMENT",
                UUID.randomUUID(),
                "PAYMENT_CREATED",
                objectMapper.readTree(payload)
        );
    }

    private void givenInsertResult(RelayMessageRequest request, int inserted)
            throws Exception {
        when(repository.insertIfAbsent(
                eq(request.eventId()), eq(SOURCE), eq(DESTINATION),
                eq(request.aggregateType()), eq(request.aggregateId()),
                eq(request.eventType()),
                eq(objectMapper.writeValueAsString(request.payload())),
                any(Instant.class)
        )).thenReturn(inserted);
    }

    private void givenExistingMessage(RelayMessageRequest request, String storedPayload)
            throws Exception {
        givenInsertResult(request, 0);

        var existing = RelayMessage.pending(
                request.eventId(), SOURCE, DESTINATION,
                request.aggregateType(), request.aggregateId(), request.eventType(),
                storedPayload, Instant.parse("2035-01-10T12:00:00Z")
        );
        when(repository.findById(request.eventId())).thenReturn(Optional.of(existing));
    }
}