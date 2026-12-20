package io.github.lukasz756.marspay.paymentnode.payment;

import io.github.lukasz756.marspay.paymentnode.account.BalanceAccount;
import io.github.lukasz756.marspay.paymentnode.inbox.InboxProcessor;
import io.github.lukasz756.marspay.paymentnode.inbox.InboxProcessorProperties;
import io.github.lukasz756.marspay.paymentnode.inbox.InboxService;
import io.github.lukasz756.marspay.paymentnode.inbox.IncomingEventRequest;
import io.github.lukasz756.marspay.paymentnode.inbox.PaymentResultPayload;
import io.github.lukasz756.marspay.paymentnode.testsupport.AbstractPaymentIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PaymentInboxIT extends AbstractPaymentIT {

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private InboxService inboxService;

    @Autowired
    private PaymentOperationRepository paymentOperationRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void storesAndProcessesDuplicatePaymentEventOnlyOnce() throws Exception {

        PaymentFixture fixture = createPaymentFixture();

        UUID sourceAccountId = fixture.sourceAccount()
                .getId();

        UUID targetAccountId = fixture.targetAccount()
                .getId();

        accountService.creditBalanceAccount(sourceAccountId, 1_000, "inbox-funding-" + UUID.randomUUID());

        Payment payment = paymentService.createPayment(sourceAccountId, targetAccountId, 300,
                                                       "inbox-payment-" + UUID.randomUUID());

        mockMvc.perform(post("/api/payments/{paymentId}/authorize", payment.getId())
                                .header(
                                        "Idempotency-Key",
                                        "lifecycle-authorization-" + UUID.randomUUID()
                                ))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("AUTHORIZATION_PENDING"));

        UUID eventId = UUID.randomUUID();
        Instant occurredAt = Instant.now();

        PaymentResultPayload payload = new PaymentResultPayload(1, payment.getId(), "AUTHORIZED", null, occurredAt);

        IncomingEventRequest request = new IncomingEventRequest(eventId, "EARTH_PAYMENT_SERVICE", "PAYMENT",
                                                                payment.getId(), "PAYMENT_AUTHORIZED",
                                                                objectMapper.valueToTree(payload));

        byte[] requestBody = objectMapper.writeValueAsBytes(request);

        mockMvc.perform(post("/internal/relay/events").contentType(MediaType.APPLICATION_JSON)
                                .with(relayJwt())
                                .content(requestBody))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Inbox-Duplicate", "false"));

        mockMvc.perform(post("/internal/relay/events").contentType(MediaType.APPLICATION_JSON)
                                .with(relayJwt())
                                .content(requestBody))
                .andExpect(status().isAccepted())
                .andExpect(header().string("Inbox-Duplicate", "true"));

        Long storedEvents = jdbcTemplate.queryForObject("""
                                                                SELECT COUNT(*)
                                                                FROM inbox_event
                                                                WHERE event_id = ?
                                                                """, Long.class, eventId);

        assertThat(storedEvents).isEqualTo(1L);

        var lease = Duration.ofMinutes(2);
        var first = inboxService.claimNext("mars-a", lease).orElseThrow();
        assertThat(jdbcTemplate.update("""
                UPDATE inbox_event SET locked_until = statement_timestamp() - interval '1 second'
                WHERE event_id = ? AND locked_by = ?
                """, eventId, "mars-a")).isEqualTo(1);

        var current = inboxService.claimNext("mars-b", lease).orElseThrow();
        assertThat(inboxService.processClaim(first)).isFalse();
        assertThat(inboxService.recordFailedAttempt(
                first, "late failure", Instant.now().plusSeconds(30), 5)).isFalse();
        assertThat(inboxService.processClaim(current)).isTrue();
        assertThat(inboxService.processClaim(current)).isFalse();

        mockMvc.perform(get("/api/payments/{paymentId}", payment.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORIZED"));

        assertThat(paymentOperationRepository.findAllByPaymentIdOrderByCreatedAtAsc(payment.getId())).extracting(
                        PaymentOperation::getType)
                .containsExactly(PaymentOperationType.CREATE, PaymentOperationType.AUTHORIZATION_REQUESTED,
                                 PaymentOperationType.AUTHORIZATION_CONFIRMED);

        String inboxStatus = jdbcTemplate.queryForObject("""
                                                                 SELECT status
                                                                 FROM inbox_event
                                                                 WHERE event_id = ?
                                                                 """, String.class, eventId);

        assertThat(inboxStatus).isEqualTo("PROCESSED");

        BalanceAccount sourceAccount = accountService.getBalanceAccount(sourceAccountId);

        assertThat(sourceAccount.getAvailableBalanceMinor()).isEqualTo(700);

        assertThat(sourceAccount.getReservedBalanceMinor()).isEqualTo(300);
    }

    @Test
    void exposesEarthDeclineReasonInPaymentAndOperationHistory() throws Exception {
        PaymentFixture fixture = createPaymentFixture();

        UUID sourceAccountId = fixture.sourceAccount()
                .getId();

        accountService.creditBalanceAccount(sourceAccountId, 1_000, "decline-funding-" + UUID.randomUUID());

        Payment payment = paymentService.createPayment(sourceAccountId, fixture.targetAccount()
                .getId(), 300, "risk-declined-" + UUID.randomUUID());

        paymentService.requestAuthorization(payment.getId());

        UUID eventId = UUID.randomUUID();
        PaymentResultPayload payload = new PaymentResultPayload(1, payment.getId(), "DECLINED", "RISK_DECLINED",
                                                                Instant.now());

        IncomingEventRequest request = new IncomingEventRequest(eventId, "EARTH_PAYMENT_SERVICE", "PAYMENT",
                                                                payment.getId(), "PAYMENT_DECLINED",
                                                                objectMapper.valueToTree(payload));

        mockMvc.perform(post("/internal/relay/events").contentType(MediaType.APPLICATION_JSON)
                                .with(relayJwt())
                                .content(objectMapper.writeValueAsBytes(request)))
                .andExpect(status().isAccepted());

        var properties = new InboxProcessorProperties(
                Duration.ofSeconds(2), Duration.ofSeconds(37), Duration.ofMillis(11500), 3, 4
        );
        new InboxProcessor(inboxService, properties).processReadyEvents();

        mockMvc.perform(get("/api/payments/{paymentId}", payment.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DECLINED"))
                .andExpect(jsonPath("$.processingReason").value("RISK_DECLINED"))
                .andExpect(jsonPath("$.updatedAt").isNotEmpty());

        mockMvc.perform(get("/api/payments/{paymentId}/operations", payment.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[2].type").value("AUTHORIZATION_DECLINED"))
                .andExpect(jsonPath("$[2].processingReason").value("RISK_DECLINED"));
    }
}
