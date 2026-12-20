package io.github.lukasz756.marspay.relay.delivery;

import io.github.lukasz756.marspay.relay.message.ClaimedRelayMessage;
import io.github.lukasz756.marspay.relay.message.RelayDeliveryMessage;
import io.github.lukasz756.marspay.relay.message.RelayDeliveryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RelayDispatcherTest {

    private static final Duration LEASE = Duration.ofSeconds(37);

    @Mock
    private RelayDeliveryService deliveryService;

    @Mock
    private RelayTransport transport;

    private RelayDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        var properties = new RelayDispatcherProperties(
                Duration.ofSeconds(2), LEASE, Duration.ofSeconds(11), 3, 4
        );
        dispatcher = new RelayDispatcher(deliveryService, transport, properties);
    }

    @Test
    void deliversClaimedMessageAndRecordsSuccessWithTheSameWorker() {
        ClaimedRelayMessage claim = claimedMessage();
        givenOneClaim(claim);
        when(deliveryService.markDelivered(anyString(), eq(claim))).thenReturn(true);

        dispatcher.dispatchReadyMessages();

        var worker = ArgumentCaptor.forClass(String.class);
        var order = inOrder(deliveryService, transport);
        order.verify(deliveryService).claimNext(worker.capture(), eq(LEASE));
        order.verify(transport).deliver(claim.message());
        order.verify(deliveryService).markDelivered(worker.getValue(), claim);
        order.verify(deliveryService).claimNext(worker.getValue(), LEASE);

        assertThat(worker.getValue()).isNotBlank();
        verify(deliveryService, never())
                .recordFailedAttempt(anyString(), any(), any(), anyLong(), anyInt());
    }

    @Test
    void recordsTransportFailureWithTheSameWorkerAndClaim() {
        ClaimedRelayMessage claim = claimedMessage();
        givenOneClaim(claim);
        doThrow(new RuntimeException("connection timeout"))
                .when(transport).deliver(claim.message());
        when(deliveryService.recordFailedAttempt(
                anyString(), eq(claim), eq("RuntimeException: connection timeout"),
                eq(11L), eq(4)
        )).thenReturn(true);

        dispatcher.dispatchReadyMessages();

        var worker = ArgumentCaptor.forClass(String.class);
        var order = inOrder(deliveryService, transport);
        order.verify(deliveryService).claimNext(worker.capture(), eq(LEASE));
        order.verify(transport).deliver(claim.message());
        order.verify(deliveryService).recordFailedAttempt(
                worker.getValue(), claim, "RuntimeException: connection timeout", 11L, 4);
        order.verify(deliveryService).claimNext(worker.getValue(), LEASE);

        verify(deliveryService, never()).markDelivered(anyString(), any());
    }

    @Test
    void stopsWhenThereIsNoMessageToClaim() {
        when(deliveryService.claimNext(anyString(), eq(LEASE))).thenReturn(Optional.empty());

        dispatcher.dispatchReadyMessages();

        verify(deliveryService).claimNext(anyString(), eq(LEASE));
        verifyNoInteractions(transport);
    }

    @Test
    void stopsAfterTheConfiguredRecordLimitEvenWhenMoreMessagesAreReady() {
        var first = claimedMessage();
        var second = claimedMessage();
        var third = claimedMessage();
        var extra = claimedMessage();
        when(deliveryService.claimNext(anyString(), eq(LEASE))).thenReturn(
                Optional.of(first), Optional.of(second), Optional.of(third),
                Optional.of(extra), Optional.empty()
        );
        when(deliveryService.markDelivered(anyString(), any())).thenReturn(true);

        dispatcher.dispatchReadyMessages();

        verify(deliveryService, times(3)).claimNext(anyString(), eq(LEASE));
        verify(transport).deliver(first.message());
        verify(transport).deliver(second.message());
        verify(transport).deliver(third.message());
        verifyNoMoreInteractions(transport);
    }

    private void givenOneClaim(ClaimedRelayMessage claim) {
        when(deliveryService.claimNext(anyString(), eq(LEASE)))
                .thenReturn(Optional.of(claim), Optional.empty());
    }

    private ClaimedRelayMessage claimedMessage() {
        var message = new RelayDeliveryMessage(
                UUID.randomUUID(),
                "MARS_PAYMENT_NODE",
                "EARTH_PAYMENT_SERVICE",
                "PAYMENT",
                UUID.randomUUID(),
                "PAYMENT_CREATED",
                "{\"schemaVersion\":1}",
                Instant.parse("2035-01-10T12:00:00Z")
        );

        return new ClaimedRelayMessage(message, UUID.randomUUID());
    }
}
