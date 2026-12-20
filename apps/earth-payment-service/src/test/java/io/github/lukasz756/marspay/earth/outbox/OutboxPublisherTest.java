package io.github.lukasz756.marspay.earth.outbox;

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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OutboxPublisherTest {

    private static final Duration LEASE = Duration.ofSeconds(37);

    @Mock
    private OutboxService service;

    @Mock
    private OutboxTransport transport;

    private OutboxPublisher publisher;

    @BeforeEach
    void setUp() {
        var properties = new OutboxPublisherProperties(Duration.ofSeconds(2), LEASE, Duration.ofSeconds(11), 3, 4);
        publisher = new OutboxPublisher(service, transport, properties);
    }

    @Test
    void claimsWithTheConfiguredLeaseAndStopsAtTheRecordLimit() {
        var first = claim();
        var second = claim();
        var third = claim();
        var extra = claim();
        when(service.claimNext(anyString(), eq(LEASE))).thenReturn(
                Optional.of(first), Optional.of(second), Optional.of(third),
                Optional.of(extra), Optional.empty()
        );
        when(service.markPublished(first)).thenReturn(true);
        when(service.markPublished(second)).thenReturn(true);
        when(service.markPublished(third)).thenReturn(true);

        publisher.publishReadyEvents();

        var worker = ArgumentCaptor.forClass(String.class);
        verify(service, times(3)).claimNext(worker.capture(), eq(LEASE));
        assertThat(worker.getAllValues()).containsOnly(worker.getValue());
        assertThat(worker.getValue()).isNotBlank();
        verify(transport).publish(first.message());
        verify(transport).publish(second.message());
        verify(transport).publish(third.message());
        verify(service).markPublished(first);
        verify(service).markPublished(second);
        verify(service).markPublished(third);
        verifyNoMoreInteractions(service, transport);
    }

    @Test
    void recordsFailureWithTheConfiguredRetryDelayAndAttemptLimit() {
        var claim = claim();
        when(service.claimNext(anyString(), eq(LEASE))).thenReturn(Optional.of(claim), Optional.empty());
        when(service.recordFailedAttempt(claim, "IllegalStateException: retry", 11L, 4)).thenReturn(true);
        doThrow(new IllegalStateException("retry")).when(transport).publish(claim.message());

        publisher.publishReadyEvents();

        verify(service, times(2)).claimNext(anyString(), eq(LEASE));
        verify(service).recordFailedAttempt(claim, "IllegalStateException: retry", 11L, 4);
        verifyNoMoreInteractions(service);
    }

    private ClaimedOutboxMessage claim() {
        var message = new OutboxMessage(
                UUID.randomUUID(), OutboxAggregateType.PAYMENT, UUID.randomUUID(),
                OutboxEventType.PAYMENT_AUTHORIZED, "{}",
                Instant.parse("2035-01-10T12:00:00Z")
        );
        return new ClaimedOutboxMessage(message, "worker", UUID.randomUUID());
    }
}
