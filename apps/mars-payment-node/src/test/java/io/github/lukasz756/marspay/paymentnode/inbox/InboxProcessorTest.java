package io.github.lukasz756.marspay.paymentnode.inbox;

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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InboxProcessorTest {

    private static final Duration LEASE = Duration.ofSeconds(37);
    private static final Duration RETRY_DELAY = Duration.ofMillis(11500);

    @Mock
    private InboxService inboxService;

    private InboxProcessor processor;

    @BeforeEach
    void setUp() {
        var properties = new InboxProcessorProperties(Duration.ofSeconds(2), LEASE, RETRY_DELAY, 3, 4);
        processor = new InboxProcessor(inboxService, properties);
    }

    @Test
    void claimsWithTheConfiguredLeaseAndStopsAtTheRecordLimit() {
        var first = claim();
        var second = claim();
        var third = claim();
        var extra = claim();
        when(inboxService.claimNext(anyString(), eq(LEASE))).thenReturn(
                Optional.of(first), Optional.of(second), Optional.of(third),
                Optional.of(extra), Optional.empty()
        );
        when(inboxService.processClaim(first)).thenReturn(true);
        when(inboxService.processClaim(second)).thenReturn(true);
        when(inboxService.processClaim(third)).thenReturn(true);

        processor.processReadyEvents();

        var worker = ArgumentCaptor.forClass(String.class);
        verify(inboxService, times(3)).claimNext(worker.capture(), eq(LEASE));
        assertThat(worker.getAllValues()).containsOnly(worker.getValue());
        assertThat(worker.getValue()).isNotBlank();
        verify(inboxService).processClaim(first);
        verify(inboxService).processClaim(second);
        verify(inboxService).processClaim(third);
        verifyNoMoreInteractions(inboxService);
    }

    @Test
    void recordsFailureWithTheConfiguredRetryDelayAndAttemptLimit() {
        var claim = claim();
        when(inboxService.claimNext(anyString(), eq(LEASE)))
                .thenReturn(Optional.of(claim), Optional.empty());
        when(inboxService.processClaim(claim)).thenThrow(new IllegalStateException("retry"));

        var before = Instant.now();
        processor.processReadyEvents();
        var after = Instant.now();

        var nextAttemptAt = ArgumentCaptor.forClass(Instant.class);
        verify(inboxService).recordFailedAttempt(
                eq(claim), eq("IllegalStateException: retry"), nextAttemptAt.capture(), eq(4)
        );
        assertThat(nextAttemptAt.getValue()).isBetween(before.plus(RETRY_DELAY), after.plus(RETRY_DELAY));
    }

    private InboxClaim claim() {
        return new InboxClaim(UUID.randomUUID(), "worker", UUID.randomUUID());
    }
}
