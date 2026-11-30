package io.github.lukasz756.marspay.paymentnode.payment;

import io.github.lukasz756.marspay.paymentnode.idempotency.IdempotencyExecutor;
import io.github.lukasz756.marspay.paymentnode.idempotency.IdempotencyResult;
import io.github.lukasz756.marspay.paymentnode.idempotency.IdempotencyScope;
import io.github.lukasz756.marspay.paymentnode.idempotency.RequestHasher;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;
import java.util.function.Supplier;

@Service
public class IdempotentPaymentCommandService {

    private final PaymentService paymentService;
    private final IdempotencyExecutor idempotencyExecutor;
    private final ObjectMapper objectMapper;

    public IdempotentPaymentCommandService(
            PaymentService paymentService,
            IdempotencyExecutor idempotencyExecutor,
            ObjectMapper objectMapper
    ) {
        this.paymentService = paymentService;
        this.idempotencyExecutor = idempotencyExecutor;
        this.objectMapper = objectMapper;
    }

    public IdempotencyResult requestAuthorization(
            String idempotencyKey,
            UUID paymentId
    ) {
        return executeCommand(
                IdempotencyScope.REQUEST_PAYMENT_AUTHORIZATION,
                idempotencyKey,
                paymentId,
                () -> paymentService.requestAuthorization(paymentId)
        );
    }

    public IdempotencyResult requestCapture(
            String idempotencyKey,
            UUID paymentId
    ) {
        return executeCommand(
                IdempotencyScope.REQUEST_PAYMENT_CAPTURE,
                idempotencyKey,
                paymentId,
                () -> paymentService.requestCapture(paymentId)
        );
    }

    public IdempotencyResult requestCancel(
            String idempotencyKey,
            UUID paymentId
    ) {
        return executeCommand(
                IdempotencyScope.REQUEST_PAYMENT_CANCEL,
                idempotencyKey,
                paymentId,
                () -> paymentService.requestCancel(paymentId)
        );
    }

    public IdempotencyResult requestRefund(
            String idempotencyKey,
            UUID paymentId
    ) {
        return executeCommand(
                IdempotencyScope.REQUEST_PAYMENT_REFUND,
                idempotencyKey,
                paymentId,
                () -> paymentService.requestRefund(paymentId)
        );
    }

    private IdempotencyResult executeCommand(
            IdempotencyScope scope,
            String idempotencyKey,
            UUID paymentId,
            Supplier<Payment> action
    ) {
        String requestHash =
                RequestHasher.sha256(
                        canonicalRequest(paymentId)
                );

        return idempotencyExecutor.execute(
                scope,
                idempotencyKey,
                requestHash,
                () -> executePaymentCommand(action)
        );
    }

    private IdempotencyResult executePaymentCommand(
            Supplier<Payment> action
    ) {
        Payment payment = action.get();

        PaymentResponse response =
                PaymentResponse.from(payment);

        try {
            String responseBody =
                    objectMapper.writeValueAsString(response);

            return IdempotencyResult.firstExecution(
                    202,
                    responseBody,
                    null
            );
        } catch (JacksonException exception) {
            throw new IllegalStateException(
                    "Cannot serialize payment command response",
                    exception
            );
        }
    }

    private String canonicalRequest(UUID paymentId) {
        return "paymentId=" + paymentId;
    }
}