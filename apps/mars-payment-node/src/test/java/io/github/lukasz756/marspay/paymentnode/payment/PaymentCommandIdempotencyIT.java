package io.github.lukasz756.marspay.paymentnode.payment;

import io.github.lukasz756.marspay.paymentnode.testsupport.AbstractPaymentIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PaymentCommandIdempotencyIT extends AbstractPaymentIT {

    @Autowired
    private PaymentService paymentService;

    @Autowired
    private PaymentOperationRepository paymentOperationRepository;

    @Test
    void requestsCaptureOnlyOnceWhenRequestIsReplayed()
            throws Exception {

        Payment payment = createAuthorizedPayment();

        String idempotencyKey =
                "capture-" + UUID.randomUUID();

        MvcResult firstResult =
                mockMvc.perform(
                                post(
                                        "/api/payments/{paymentId}/capture",
                                        payment.getId()
                                )
                                        .header(
                                                "Idempotency-Key",
                                                idempotencyKey
                                        )
                        )
                        .andExpect(status().isAccepted())
                        .andExpect(content().contentType(
                                MediaType.APPLICATION_JSON
                        ))
                        .andExpect(header().doesNotExist(
                                HttpHeaders.LOCATION
                        ))
                        .andExpect(header().doesNotExist(
                                "Idempotent-Replayed"
                        ))
                        .andExpect(jsonPath("$.id").value(
                                payment.getId()
                                        .toString()
                        ))
                        .andExpect(jsonPath("$.status").value(
                                "CAPTURE_PENDING"
                        ))
                        .andReturn();

        String firstResponseBody =
                firstResult.getResponse()
                        .getContentAsString();

        MvcResult replayResult =
                mockMvc.perform(
                                post(
                                        "/api/payments/{paymentId}/capture",
                                        payment.getId()
                                )
                                        .header(
                                                "Idempotency-Key",
                                                idempotencyKey
                                        )
                        )
                        .andExpect(status().isAccepted())
                        .andExpect(header().doesNotExist(
                                HttpHeaders.LOCATION
                        ))
                        .andExpect(header().string(
                                "Idempotent-Replayed",
                                "true"
                        ))
                        .andReturn();

        assertThat(replayResult.getResponse()
                           .getContentAsString())
                .isEqualTo(firstResponseBody);

        assertThat(countOperations(
                payment.getId(),
                PaymentOperationType.CAPTURE_REQUESTED
        )).isEqualTo(1);

        assertThat(paymentService.getPayment(payment.getId())
                           .getStatus())
                .isEqualTo(PaymentStatus.CAPTURE_PENDING);
    }

    @Test
    void rejectsReusingCaptureKeyForDifferentPayment()
            throws Exception {

        Payment firstPayment = createAuthorizedPayment();
        Payment secondPayment = createAuthorizedPayment();

        String idempotencyKey =
                "capture-payment-conflict-" + UUID.randomUUID();

        mockMvc.perform(
                        post(
                                "/api/payments/{paymentId}/capture",
                                firstPayment.getId()
                        )
                                .header(
                                        "Idempotency-Key",
                                        idempotencyKey
                                )
                )
                .andExpect(status().isAccepted());

        mockMvc.perform(
                        post(
                                "/api/payments/{paymentId}/capture",
                                secondPayment.getId()
                        )
                                .header(
                                        "Idempotency-Key",
                                        idempotencyKey
                                )
                )
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(
                        MediaType.APPLICATION_PROBLEM_JSON
                ))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.title").value(
                        "Idempotency key conflict"
                ));

        assertThat(countOperations(
                firstPayment.getId(),
                PaymentOperationType.CAPTURE_REQUESTED
        )).isEqualTo(1);

        assertThat(countOperations(
                secondPayment.getId(),
                PaymentOperationType.CAPTURE_REQUESTED
        )).isZero();

        assertThat(paymentService.getPayment(
                        firstPayment.getId()
                )
                           .getStatus()).isEqualTo(
                PaymentStatus.CAPTURE_PENDING
        );

        assertThat(paymentService.getPayment(
                        secondPayment.getId()
                )
                           .getStatus()).isEqualTo(
                PaymentStatus.AUTHORIZED
        );
    }

    @Test
    void requestsCancellationOnlyOnceWhenRequestIsReplayed()
            throws Exception {

        Payment payment = createAuthorizedPayment();

        String idempotencyKey =
                "cancel-" + UUID.randomUUID();

        MvcResult firstResult =
                mockMvc.perform(
                                post(
                                        "/api/payments/{paymentId}/cancel",
                                        payment.getId()
                                )
                                        .header(
                                                "Idempotency-Key",
                                                idempotencyKey
                                        )
                        )
                        .andExpect(status().isAccepted())
                        .andExpect(header().doesNotExist(
                                "Idempotent-Replayed"
                        ))
                        .andExpect(jsonPath("$.status").value(
                                "CANCEL_PENDING"
                        ))
                        .andReturn();

        MvcResult replayResult =
                mockMvc.perform(
                                post(
                                        "/api/payments/{paymentId}/cancel",
                                        payment.getId()
                                )
                                        .header(
                                                "Idempotency-Key",
                                                idempotencyKey
                                        )
                        )
                        .andExpect(status().isAccepted())
                        .andExpect(header().string(
                                "Idempotent-Replayed",
                                "true"
                        ))
                        .andReturn();

        assertThat(replayResult.getResponse()
                           .getContentAsString())
                .isEqualTo(
                        firstResult.getResponse()
                                .getContentAsString()
                );

        assertThat(countOperations(
                payment.getId(),
                PaymentOperationType.CANCEL_REQUESTED
        )).isEqualTo(1);

        assertThat(paymentService.getPayment(payment.getId())
                           .getStatus())
                .isEqualTo(PaymentStatus.CANCEL_PENDING);
    }

    @Test
    void requestsRefundOnlyOnceWhenRequestIsReplayed()
            throws Exception {

        Payment payment = createCapturedPayment();

        String idempotencyKey =
                "refund-" + UUID.randomUUID();

        MvcResult firstResult =
                mockMvc.perform(
                                post(
                                        "/api/payments/{paymentId}/refund",
                                        payment.getId()
                                )
                                        .header(
                                                "Idempotency-Key",
                                                idempotencyKey
                                        )
                        )
                        .andExpect(status().isAccepted())
                        .andExpect(header().doesNotExist(
                                "Idempotent-Replayed"
                        ))
                        .andExpect(jsonPath("$.status").value(
                                "REFUND_PENDING"
                        ))
                        .andReturn();

        MvcResult replayResult =
                mockMvc.perform(
                                post(
                                        "/api/payments/{paymentId}/refund",
                                        payment.getId()
                                )
                                        .header(
                                                "Idempotency-Key",
                                                idempotencyKey
                                        )
                        )
                        .andExpect(status().isAccepted())
                        .andExpect(header().string(
                                "Idempotent-Replayed",
                                "true"
                        ))
                        .andReturn();

        assertThat(replayResult.getResponse()
                           .getContentAsString())
                .isEqualTo(
                        firstResult.getResponse()
                                .getContentAsString()
                );

        assertThat(countOperations(
                payment.getId(),
                PaymentOperationType.REFUND_REQUESTED
        )).isEqualTo(1);

        assertThat(paymentService.getPayment(payment.getId())
                           .getStatus())
                .isEqualTo(PaymentStatus.REFUND_PENDING);
    }

    private Payment createCapturedPayment() {
        Payment payment = createAuthorizedPayment();

        paymentService.requestCapture(payment.getId());
        paymentService.confirmCapture(payment.getId());

        return paymentService.getPayment(payment.getId());
    }

    private Payment createAuthorizedPayment() {
        PaymentFixture fixture = createPaymentFixture();

        UUID sourceAccountId =
                fixture.sourceAccount()
                        .getId();

        UUID targetAccountId =
                fixture.targetAccount()
                        .getId();

        accountService.creditBalanceAccount(
                sourceAccountId,
                1_000,
                "command-funding-" + UUID.randomUUID()
        );

        Payment payment =
                paymentService.createPayment(
                        sourceAccountId,
                        targetAccountId,
                        300,
                        "command-payment-" + UUID.randomUUID()
                );

        paymentService.requestAuthorization(payment.getId());
        paymentService.confirmAuthorization(payment.getId());

        return paymentService.getPayment(payment.getId());
    }

    private long countOperations(
            UUID paymentId,
            PaymentOperationType type
    ) {
        return paymentOperationRepository
                .findAllByPaymentIdOrderByCreatedAtAsc(paymentId)
                .stream()
                .filter(operation -> operation.getType() == type)
                .count();
    }
}