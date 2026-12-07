package io.github.lukasz756.marspay.paymentnode.payment;

import io.github.lukasz756.marspay.paymentnode.account.BalanceAccount;
import io.github.lukasz756.marspay.paymentnode.inbox.InboxProcessor;
import io.github.lukasz756.marspay.paymentnode.inbox.InboxService;
import io.github.lukasz756.marspay.paymentnode.inbox.IncomingEventRequest;
import io.github.lukasz756.marspay.paymentnode.inbox.PaymentResultPayload;
import io.github.lukasz756.marspay.paymentnode.ledger.LedgerEntryResponse;
import io.github.lukasz756.marspay.paymentnode.ledger.LedgerService;
import io.github.lukasz756.marspay.paymentnode.ledger.LedgerTransactionResponse;
import io.github.lukasz756.marspay.paymentnode.ledger.LedgerTransactionType;
import io.github.lukasz756.marspay.paymentnode.testsupport.AbstractPaymentIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PaymentLifecycleIT extends AbstractPaymentIT {

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private InboxService inboxService;

    @Autowired
    private PaymentOperationRepository paymentOperationRepository;

    @Autowired
    private LedgerService ledgerService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void acceptsCaptureBeforeEarthAuthorizationAndSendsItOnceAfterApproval() throws Exception {

        PaymentFixture fixture = createPaymentFixture();

        UUID sourceAccountId = fixture.sourceAccount()
                .getId();

        UUID targetAccountId = fixture.targetAccount()
                .getId();

        accountService.creditBalanceAccount(sourceAccountId, 1_000, "lifecycle-funding-" + UUID.randomUUID());

        Payment payment = paymentService.createPayment(sourceAccountId, targetAccountId, 300,
                                                       "lifecycle-" + UUID.randomUUID());

        mockMvc.perform(post("/api/payments/{paymentId}/authorize", payment.getId())
                                .header(
                                        "Idempotency-Key",
                                        "lifecycle-authorization-" + UUID.randomUUID()
                                ))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(payment.getId()
                                                          .toString()))
                .andExpect(jsonPath("$.status").value("AUTHORIZATION_PENDING"));

        BalanceAccount sourceAfterAuthorizationRequest = accountService.getBalanceAccount(sourceAccountId);

        assertThat(sourceAfterAuthorizationRequest.getAvailableBalanceMinor()).isEqualTo(700);

        assertThat(sourceAfterAuthorizationRequest.getReservedBalanceMinor()).isEqualTo(300);

        String captureKey = UUID.randomUUID().toString();
        submitCommand(payment.getId(), "capture", captureKey)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("CAPTURE_PENDING"));
        submitCommand(payment.getId(), "capture", captureKey)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("CAPTURE_PENDING"));
        assertThat(countOutboxEvents(payment.getId(), "PAYMENT_CAPTURE_REQUESTED")).isZero();

        receiveAndProcessPaymentResult(payment.getId(), "PAYMENT_AUTHORIZED", "AUTHORIZED");
        receiveAndProcessPaymentResult(payment.getId(), "PAYMENT_AUTHORIZED", "AUTHORIZED");
        assertThat(paymentService.getPayment(payment.getId()).getStatus()).isEqualTo(PaymentStatus.CAPTURE_PENDING);
        assertThat(countOutboxEvents(payment.getId(), "PAYMENT_CAPTURE_REQUESTED")).isEqualTo(1);

        receiveAndProcessPaymentResult(payment.getId(), "PAYMENT_CAPTURED", "CAPTURED");

        mockMvc.perform(get("/api/payments/{paymentId}", payment.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CAPTURED"))
                .andExpect(jsonPath("$.amountMinor").value(300));

        BalanceAccount sourceAfterCapture = accountService.getBalanceAccount(sourceAccountId);

        BalanceAccount targetAfterCapture = accountService.getBalanceAccount(targetAccountId);

        assertThat(sourceAfterCapture.getAvailableBalanceMinor()).isEqualTo(700);

        assertThat(sourceAfterCapture.getReservedBalanceMinor()).isZero();

        assertThat(targetAfterCapture.getAvailableBalanceMinor()).isEqualTo(300);

        assertThat(targetAfterCapture.getReservedBalanceMinor()).isZero();

        assertThat(paymentOperationRepository.findAllByPaymentIdOrderByCreatedAtAsc(payment.getId())).extracting(
                        PaymentOperation::getType)
                .containsExactly(PaymentOperationType.CREATE, PaymentOperationType.AUTHORIZATION_REQUESTED,
                                 PaymentOperationType.CAPTURE_REQUESTED, PaymentOperationType.AUTHORIZATION_CONFIRMED,
                                 PaymentOperationType.CAPTURE_CONFIRMED);

        List<LedgerTransactionResponse> ledger = ledgerService.getPaymentLedger(payment.getId());

        assertThat(ledger).extracting(LedgerTransactionResponse::type)
                .containsExactly(LedgerTransactionType.PAYMENT_AUTHORIZE, LedgerTransactionType.PAYMENT_CAPTURE);

        assertThat(ledger).allSatisfy(transaction -> {
            assertThat(transaction.entries()).hasSize(2);

            long total = transaction.entries()
                    .stream()
                    .mapToLong(LedgerEntryResponse::amountMinor)
                    .sum();

            assertThat(total).isZero();
        });
    }

    @Test
    void releasesReservationWhenEarthDeclinesAuthorizationWithCaptureQueued() throws Exception {
        Payment payment = createLocallyAuthorizedPayment();
        UUID paymentId = payment.getId();

        submitCommand(paymentId, "capture", UUID.randomUUID().toString()).andExpect(status().isAccepted());
        receiveAndProcessPaymentResult(paymentId, "PAYMENT_DECLINED", "DECLINED", "RISK_DECLINED");

        assertThat(paymentService.getPayment(paymentId).getStatus()).isEqualTo(PaymentStatus.DECLINED);
        assertThat(countOutboxEvents(paymentId, "PAYMENT_CAPTURE_REQUESTED")).isZero();
        assertSourceBalance(payment, 5_000, 0);
    }

    @Test
    void releasesReservationOnEarlyCancelAndReconcilesLateAuthorization() throws Exception {
        Payment payment = createLocallyAuthorizedPayment();
        UUID paymentId = payment.getId();

        submitCommand(paymentId, "cancel", UUID.randomUUID().toString())
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("CANCEL_PENDING"));
        assertSourceBalance(payment, 5_000, 0);
        assertThat(countOutboxEvents(paymentId, "PAYMENT_CANCEL_REQUESTED")).isZero();
        submitCommand(paymentId, "capture", UUID.randomUUID().toString()).andExpect(status().isConflict());

        receiveAndProcessPaymentResult(paymentId, "PAYMENT_AUTHORIZED", "AUTHORIZED");
        assertThat(countOutboxEvents(paymentId, "PAYMENT_CANCEL_REQUESTED")).isEqualTo(1);
        assertSourceBalance(payment, 5_000, 0);
        receiveAndProcessPaymentResult(paymentId, "PAYMENT_CANCELLED", "CANCELLED");
        receiveAndProcessPaymentResult(paymentId, "PAYMENT_AUTHORIZED", "AUTHORIZED");

        assertThat(paymentService.getPayment(paymentId).getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertSourceBalance(payment, 5_000, 0);
    }

    @Test
    void completesEarlyCancelWhenEarthDeclinesAuthorization() throws Exception {
        Payment payment = createLocallyAuthorizedPayment();
        UUID paymentId = payment.getId();

        submitCommand(paymentId, "cancel", UUID.randomUUID().toString()).andExpect(status().isAccepted());
        receiveAndProcessPaymentResult(paymentId, "PAYMENT_DECLINED", "DECLINED", "RISK_DECLINED");

        assertThat(paymentService.getPayment(paymentId).getStatus()).isEqualTo(PaymentStatus.CANCELLED);
        assertThat(countOutboxEvents(paymentId, "PAYMENT_CANCEL_REQUESTED")).isZero();
        assertSourceBalance(payment, 5_000, 0);
    }

    @Test
    void releasesReservationOnceAfterDefinitiveCaptureFailure() throws Exception {
        Payment payment = createLocallyAuthorizedPayment();
        UUID paymentId = payment.getId();

        receiveAndProcessPaymentResult(paymentId, "PAYMENT_AUTHORIZED", "AUTHORIZED");
        submitCommand(paymentId, "capture", UUID.randomUUID().toString()).andExpect(status().isAccepted());
        receiveAndProcessPaymentResult(paymentId, "PAYMENT_CAPTURE_FAILED", "CAPTURE_FAILED", "ACCOUNT_SUSPENDED");
        receiveAndProcessPaymentResult(paymentId, "PAYMENT_CAPTURE_FAILED", "CAPTURE_FAILED", "ACCOUNT_SUSPENDED");

        assertThat(paymentService.getPayment(paymentId).getStatus()).isEqualTo(PaymentStatus.CAPTURE_FAILED);
        assertSourceBalance(payment, 5_000, 0);
        submitCommand(paymentId, "refund", UUID.randomUUID().toString()).andExpect(status().isConflict());
    }

    @Test
    void acceptsExactlyOneOfConcurrentCaptureAndCancel() throws Exception {
        Payment payment = createLocallyAuthorizedPayment();
        UUID paymentId = payment.getId();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var capture = executor.submit(() -> commandStatusAfter(ready, start, paymentId, "capture"));
            var cancel = executor.submit(() -> commandStatusAfter(ready, start, paymentId, "cancel"));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            int captureStatus = capture.get(10, TimeUnit.SECONDS);
            int cancelStatus = cancel.get(10, TimeUnit.SECONDS);
            assertThat(List.of(captureStatus, cancelStatus)).containsExactlyInAnyOrder(202, 409);

            if (captureStatus == 202) {
                assertThat(paymentService.getPayment(paymentId).getStatus()).isEqualTo(PaymentStatus.CAPTURE_PENDING);
                assertSourceBalance(payment, 2_000, 3_000);
            } else {
                assertThat(paymentService.getPayment(paymentId).getStatus()).isEqualTo(PaymentStatus.CANCEL_PENDING);
                assertSourceBalance(payment, 5_000, 0);
            }
        }
    }

    private Payment createLocallyAuthorizedPayment() {
        PaymentFixture fixture = createPaymentFixture();
        UUID sourceAccountId = fixture.sourceAccount().getId();
        accountService.creditBalanceAccount(sourceAccountId, 5_000, "lifecycle-funding-" + UUID.randomUUID());
        Payment payment = paymentService.createPayment(sourceAccountId, fixture.targetAccount().getId(), 3_000,
                                                       "lifecycle-" + UUID.randomUUID());
        return paymentService.requestAuthorization(payment.getId());
    }

    private ResultActions submitCommand(UUID paymentId, String command, String key) throws Exception {
        return mockMvc.perform(post("/api/payments/{paymentId}/{command}", paymentId, command)
                                       .header("Idempotency-Key", key));
    }

    private int commandStatusAfter(CountDownLatch ready, CountDownLatch start, UUID paymentId, String command)
            throws Exception {
        ready.countDown();
        assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
        return submitCommand(paymentId, command, UUID.randomUUID().toString()).andReturn().getResponse().getStatus();
    }

    private Long countOutboxEvents(UUID paymentId, String eventType) {
        return jdbcTemplate.queryForObject(
                "select count(*) from outbox_event where aggregate_id = ? and event_type = ?",
                Long.class, paymentId, eventType);
    }

    private void assertSourceBalance(Payment payment, long available, long reserved) {
        BalanceAccount source = accountService.getBalanceAccount(payment.getSourceBalanceAccountId());
        assertThat(source.getAvailableBalanceMinor()).isEqualTo(available);
        assertThat(source.getReservedBalanceMinor()).isEqualTo(reserved);
    }

    private void receiveAndProcessPaymentResult(UUID paymentId, String eventType, String paymentStatus) throws Exception {
        receiveAndProcessPaymentResult(paymentId, eventType, paymentStatus, null);
    }

    private void receiveAndProcessPaymentResult(UUID paymentId, String eventType, String paymentStatus, String reason)
            throws Exception {

        UUID eventId = UUID.randomUUID();
        Instant occurredAt = Instant.now();

        PaymentResultPayload payload = new PaymentResultPayload(1, paymentId, paymentStatus, reason, occurredAt);

        IncomingEventRequest request = new IncomingEventRequest(eventId, "EARTH_PAYMENT_SERVICE", "PAYMENT",
                                                                paymentId, eventType,
                                                                objectMapper.valueToTree(payload));

        byte[] body = objectMapper.writeValueAsBytes(request);
        var processor = new InboxProcessor(inboxService);

        mockMvc.perform(post("/internal/relay/events").contentType(MediaType.APPLICATION_JSON)
                        .with(relayJwt()).content(body))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Inbox-Duplicate", "false"));
        processor.processReadyEvents();

        if ("PAYMENT_CAPTURED".equals(eventType)) {
            mockMvc.perform(post("/internal/relay/events").contentType(MediaType.APPLICATION_JSON)
                            .with(relayJwt()).content(body))
                    .andExpect(status().isAccepted())
                    .andExpect(header().string("Inbox-Duplicate", "true"));
            processor.processReadyEvents();
        }
    }
}
