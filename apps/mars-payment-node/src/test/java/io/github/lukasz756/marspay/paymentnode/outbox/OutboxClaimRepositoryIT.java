package io.github.lukasz756.marspay.paymentnode.outbox;

import io.github.lukasz756.marspay.paymentnode.testsupport.PostgresTestConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.AssertionsForClassTypes.assertThatThrownBy;

@SpringBootTest
@Import(PostgresTestConfiguration.class)
class OutboxClaimRepositoryIT {

    @Autowired
    private OutboxService outboxService;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @BeforeEach
    void cleanDatabase() {
        outboxEventRepository.deleteAll();
    }

    @Test
    void concurrentWorkersDoNotClaimTheSameEvents() throws Exception {
        List<OutboxEvent> events = new ArrayList<>();

        for (int i = 0; i < 100; i++) {
            events.add(
                    OutboxEvent.pendingPayment(
                            UUID.randomUUID(),
                            OutboxEventType.PAYMENT_CREATED,
                            "{}"
                    )
            );
        }

        outboxEventRepository.saveAllAndFlush(events);

        Instant now = Instant.now().plusSeconds(1);
        Instant lockedUntil = now.plusSeconds(60);

        CountDownLatch workersReady = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            Future<List<ClaimedOutboxMessage>> firstWorker =
                    executor.submit(() -> {
                        workersReady.countDown();
                        start.await();

                        return outboxService.claimReadyEvents(
                                now,
                                lockedUntil,
                                "worker-1",
                                50
                        );
                    });

            Future<List<ClaimedOutboxMessage>> secondWorker =
                    executor.submit(() -> {
                        workersReady.countDown();
                        start.await();

                        return outboxService.claimReadyEvents(
                                now,
                                lockedUntil,
                                "worker-2",
                                50
                        );
                    });

            workersReady.await();
            start.countDown();

            List<ClaimedOutboxMessage> firstClaim =
                    firstWorker.get();

            List<ClaimedOutboxMessage> secondClaim =
                    secondWorker.get();

            Set<UUID> firstIds = eventIds(firstClaim);
            Set<UUID> secondIds = eventIds(secondClaim);

            assertThat(firstClaim).hasSize(50);
            assertThat(secondClaim).hasSize(50);

            assertThat(firstIds)
                    .doesNotContainAnyElementsOf(secondIds);

            Set<UUID> allClaimedIds = new HashSet<>(firstIds);
            allClaimedIds.addAll(secondIds);

            assertThat(allClaimedIds).hasSize(100);

            assertThat(firstClaim)
                    .allSatisfy(claimed ->
                                        assertThat(claimed.claimToken()).isNotNull()
                    );

            assertThat(secondClaim)
                    .allSatisfy(claimed ->
                                        assertThat(claimed.claimToken()).isNotNull()
                    );
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void activeLeaseCannotBeClaimedByAnotherWorker() {
        OutboxEvent event = OutboxEvent.pendingPayment(
                UUID.randomUUID(),
                OutboxEventType.PAYMENT_CREATED,
                "{}"
        );

        outboxEventRepository.saveAndFlush(event);

        Instant now = Instant.now().plusSeconds(1);
        Instant lockedUntil = now.plusSeconds(60);

        List<ClaimedOutboxMessage> firstClaim =
                outboxService.claimReadyEvents(
                        now,
                        lockedUntil,
                        "worker-1",
                        1
                );

        Instant secondAttemptAt = now.plusSeconds(30);

        List<ClaimedOutboxMessage> secondClaim =
                outboxService.claimReadyEvents(
                        secondAttemptAt,
                        secondAttemptAt.plusSeconds(60),
                        "worker-2",
                        1
                );

        assertThat(firstClaim).hasSize(1);
        assertThat(secondClaim).isEmpty();
    }

    @Test
    void expiredLeaseCanBeReclaimedAndOldTokenCannotAcknowledgeEvent() {
        OutboxEvent event = OutboxEvent.pendingPayment(
                UUID.randomUUID(),
                OutboxEventType.PAYMENT_CREATED,
                "{}"
        );

        outboxEventRepository.saveAndFlush(event);

        Instant firstClaimAt = Instant.now().plusSeconds(1);
        Instant firstLockedUntil = firstClaimAt.plusSeconds(60);

        ClaimedOutboxMessage firstClaim =
                outboxService.claimReadyEvents(
                        firstClaimAt,
                        firstLockedUntil,
                        "worker-1",
                        1
                ).getFirst();

        Instant secondClaimAt = firstLockedUntil.plusMillis(1);

        ClaimedOutboxMessage secondClaim =
                outboxService.claimReadyEvents(
                        secondClaimAt,
                        secondClaimAt.plusSeconds(60),
                        "worker-2",
                        1
                ).getFirst();

        assertThat(secondClaim.message().eventId())
                .isEqualTo(firstClaim.message().eventId());

        assertThat(secondClaim.claimToken())
                .isNotEqualTo(firstClaim.claimToken());

        assertThatThrownBy(() ->
                                   outboxService.markPublished(
                                           firstClaim.message().eventId(),
                                           firstClaim.claimToken(),
                                           secondClaimAt
                                   )
        )
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Outbox event is owned by another worker");

        outboxService.markPublished(
                secondClaim.message().eventId(),
                secondClaim.claimToken(),
                secondClaimAt
        );

        OutboxEvent publishedEvent = outboxEventRepository
                .findById(event.getId())
                .orElseThrow();

        assertThat(publishedEvent.getStatus())
                .isEqualTo(OutboxEventStatus.PUBLISHED);

        assertThat(publishedEvent.getAttemptCount()).isOne();
        assertThat(publishedEvent.getPublishedAt()).isNotNull();
        assertThat(publishedEvent.getLockedBy()).isNull();
        assertThat(publishedEvent.getLockedUntil()).isNull();
        assertThat(publishedEvent.getClaimToken()).isNull();
    }

    @Test
    void failedAttemptReleasesClaimAndSchedulesRetry() {
        OutboxEvent event = OutboxEvent.pendingPayment(
                UUID.randomUUID(),
                OutboxEventType.PAYMENT_CREATED,
                "{}"
        );

        outboxEventRepository.saveAndFlush(event);

        Instant firstAttemptAt = Instant.now().plusSeconds(1);

        ClaimedOutboxMessage firstClaim =
                outboxService.claimReadyEvents(
                        firstAttemptAt,
                        firstAttemptAt.plusSeconds(60),
                        "worker-1",
                        1
                ).getFirst();

        Instant nextAttemptAt = firstAttemptAt.plusSeconds(30);

        outboxService.recordFailedAttempt(
                event.getId(),
                firstClaim.claimToken(),
                "Relay unavailable",
                nextAttemptAt,
                3
        );

        OutboxEvent pendingEvent = outboxEventRepository
                .findById(event.getId())
                .orElseThrow();

        assertThat(pendingEvent.getStatus())
                .isEqualTo(OutboxEventStatus.PENDING);

        assertThat(pendingEvent.getAttemptCount()).isOne();
        assertThat(pendingEvent.getLastError())
                .isEqualTo("Relay unavailable");

        assertThat(pendingEvent.getLockedBy()).isNull();
        assertThat(pendingEvent.getLockedUntil()).isNull();
        assertThat(pendingEvent.getClaimToken()).isNull();

        List<ClaimedOutboxMessage> tooEarly =
                outboxService.claimReadyEvents(
                        nextAttemptAt.minusMillis(1),
                        nextAttemptAt.plusSeconds(60),
                        "worker-2",
                        1
                );

        assertThat(tooEarly).isEmpty();

        ClaimedOutboxMessage retryClaim =
                outboxService.claimReadyEvents(
                        nextAttemptAt.plusMillis(1),
                        nextAttemptAt.plusSeconds(60),
                        "worker-2",
                        1
                ).getFirst();

        assertThat(retryClaim.message().eventId())
                .isEqualTo(event.getId());

        assertThat(retryClaim.claimToken())
                .isNotEqualTo(firstClaim.claimToken());
    }

    @Test
    void eventBecomesFailedAfterMaximumAttempts() {
        OutboxEvent event = OutboxEvent.pendingPayment(
                UUID.randomUUID(),
                OutboxEventType.PAYMENT_CREATED,
                "{}"
        );

        outboxEventRepository.saveAndFlush(event);

        Instant attemptAt = Instant.now().plusSeconds(1);

        ClaimedOutboxMessage claim =
                outboxService.claimReadyEvents(
                        attemptAt,
                        attemptAt.plusSeconds(60),
                        "worker-1",
                        1
                ).getFirst();

        outboxService.recordFailedAttempt(
                event.getId(),
                claim.claimToken(),
                "Permanent relay failure",
                attemptAt.plusSeconds(30),
                1
        );

        OutboxEvent failedEvent = outboxEventRepository
                .findById(event.getId())
                .orElseThrow();

        assertThat(failedEvent.getStatus())
                .isEqualTo(OutboxEventStatus.FAILED);

        assertThat(failedEvent.getAttemptCount()).isOne();
        assertThat(failedEvent.getLastError())
                .isEqualTo("Permanent relay failure");

        assertThat(failedEvent.getLockedBy()).isNull();
        assertThat(failedEvent.getLockedUntil()).isNull();
        assertThat(failedEvent.getClaimToken()).isNull();

        List<ClaimedOutboxMessage> laterClaim =
                outboxService.claimReadyEvents(
                        attemptAt.plusSeconds(300),
                        attemptAt.plusSeconds(360),
                        "worker-2",
                        1
                );

        assertThat(laterClaim).isEmpty();
    }

    private Set<UUID> eventIds(
            List<ClaimedOutboxMessage> claimedMessages
    ) {
        Set<UUID> eventIds = new HashSet<>();

        for (ClaimedOutboxMessage claimedMessage : claimedMessages) {
            eventIds.add(claimedMessage.message().eventId());
        }

        return eventIds;
    }
}