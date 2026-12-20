package io.github.lukasz756.marspay.paymentnode.outbox;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OutboxPublisherTest {

    private static final Duration LEASE = Duration.ofMillis(37500);
    private static final Duration RETRY_DELAY = Duration.ofMillis(11500);

    @Mock
    private OutboxService service;

    @Mock
    private OutboxTransport transport;

    private OutboxPublisher publisher;

    @BeforeEach
    void setUp() {
        var properties = new OutboxPublisherProperties(Duration.ofSeconds(2), LEASE, RETRY_DELAY, 3, 4);
        publisher = new OutboxPublisher(service, transport, properties);
    }

    @Test
    void claimsOneBatchWithTheConfiguredSizeAndLeaseAndAcknowledgesEachMessage() {
        var first = claim();
        var second = claim();
        when(service.claimReadyEvents(any(), any(), anyString(), anyInt())).thenReturn(List.of(first, second));

        publisher.publishReadyEvents();

        var now = ArgumentCaptor.forClass(Instant.class);
        var lockedUntil = ArgumentCaptor.forClass(Instant.class);
        var worker = ArgumentCaptor.forClass(String.class);
        var order = inOrder(service, transport);
        order.verify(service).claimReadyEvents(now.capture(), lockedUntil.capture(), worker.capture(), eq(3));
        order.verify(transport).publish(first.message());
        order.verify(service).markPublished(eq(first.message().eventId()), eq(first.claimToken()), any());
        order.verify(transport).publish(second.message());
        order.verify(service).markPublished(eq(second.message().eventId()), eq(second.claimToken()), any());
        verifyNoMoreInteractions(service, transport);

        assertThat(lockedUntil.getValue()).isEqualTo(now.getValue().plus(LEASE));
        assertThat(worker.getValue()).startsWith("mars-payment-node-");
    }

    @Test
    void recordsFailureWithTheConfiguredRetryDelayAndAttemptLimit() {
        var claim = claim();
        when(service.claimReadyEvents(any(), any(), anyString(), eq(3))).thenReturn(List.of(claim));
        doThrow(new IllegalStateException("retry")).when(transport).publish(claim.message());

        var before = Instant.now();
        publisher.publishReadyEvents();
        var after = Instant.now();

        var nextAttemptAt = ArgumentCaptor.forClass(Instant.class);
        verify(service).claimReadyEvents(any(), any(), anyString(), eq(3));
        verify(service).recordFailedAttempt(
                eq(claim.message().eventId()), eq(claim.claimToken()),
                eq("IllegalStateException: retry"), nextAttemptAt.capture(), eq(4)
        );
        verifyNoMoreInteractions(service);
        assertThat(nextAttemptAt.getValue()).isBetween(before.plus(RETRY_DELAY), after.plus(RETRY_DELAY));
    }

    private ClaimedOutboxMessage claim() {
        var message = new OutboxMessage(
                UUID.randomUUID(), OutboxAggregateType.PAYMENT, UUID.randomUUID(),
                OutboxEventType.PAYMENT_AUTHORIZATION_REQUESTED, "{}",
                Instant.parse("2035-01-10T12:00:00Z")
        );
        return new ClaimedOutboxMessage(message, UUID.randomUUID());
    }
}
