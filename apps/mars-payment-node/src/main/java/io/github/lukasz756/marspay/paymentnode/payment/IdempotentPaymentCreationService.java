package io.github.lukasz756.marspay.paymentnode.payment;

import io.github.lukasz756.marspay.paymentnode.idempotency.IdempotencyExecutor;
import io.github.lukasz756.marspay.paymentnode.idempotency.IdempotencyResult;
import io.github.lukasz756.marspay.paymentnode.idempotency.IdempotencyScope;
import io.github.lukasz756.marspay.paymentnode.idempotency.RequestHasher;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;

@Service
public class IdempotentPaymentCreationService {

    private final PaymentService paymentService;
    private final IdempotencyExecutor idempotencyExecutor;
    private final ObjectMapper objectMapper;

    public IdempotentPaymentCreationService(
            PaymentService paymentService,
            IdempotencyExecutor idempotencyExecutor,
            ObjectMapper objectMapper
    ) {
        this.paymentService = paymentService;
        this.idempotencyExecutor = idempotencyExecutor;
        this.objectMapper = objectMapper;
    }

    public IdempotencyResult createPayment(
            String idempotencyKey,
            CreatePaymentRequest request
    ) {
        String requestHash =
                RequestHasher.sha256(canonicalRequest(request));

        return idempotencyExecutor.execute(
                IdempotencyScope.CREATE_PAYMENT,
                idempotencyKey,
                requestHash,
                () -> executePaymentCreation(request)
        );
    }


    private IdempotencyResult executePaymentCreation(CreatePaymentRequest request) {
        Payment payment = paymentService.createPayment(request.sourceBalanceAccountId(),
                                                       request.targetBalanceAccountId(), request.amountMinor(),
                                                       request.reference());

        PaymentResponse response = PaymentResponse.from(payment);

        String location = URI.create("/api/payments/" + response.id())
                .toString();

        try {
            String responseBody = objectMapper.writeValueAsString(response);

            return IdempotencyResult.firstExecution(201, responseBody, location);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Cannot serialize payment response", exception);
        }
    }

    private String canonicalRequest(CreatePaymentRequest request) {
        return "source=" + request.sourceBalanceAccountId() + "\ntarget=" + request.targetBalanceAccountId() +
                "\namount=" + request.amountMinor() + "\nreference=" + request.reference()
                .trim();
    }
}