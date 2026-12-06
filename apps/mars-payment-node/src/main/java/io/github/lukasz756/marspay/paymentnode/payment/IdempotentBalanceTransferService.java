package io.github.lukasz756.marspay.paymentnode.payment;

import io.github.lukasz756.marspay.paymentnode.idempotency.IdempotencyExecutor;
import io.github.lukasz756.marspay.paymentnode.idempotency.IdempotencyResult;
import io.github.lukasz756.marspay.paymentnode.idempotency.IdempotencyScope;
import io.github.lukasz756.marspay.paymentnode.idempotency.RequestHasher;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/**
 * @deprecated Direct balance transfers are being retired. Use the payment lifecycle for sales and refunds.
 */
@Deprecated(forRemoval = true)
@Service
public class IdempotentBalanceTransferService {

    private final BalanceTransferService balanceTransferService;
    private final IdempotencyExecutor idempotencyExecutor;
    private final ObjectMapper objectMapper;

    public IdempotentBalanceTransferService(
            BalanceTransferService balanceTransferService,
            IdempotencyExecutor idempotencyExecutor,
            ObjectMapper objectMapper
    ) {
        this.balanceTransferService = balanceTransferService;
        this.idempotencyExecutor = idempotencyExecutor;
        this.objectMapper = objectMapper;
    }
    public IdempotencyResult createBalanceTransfer(
            String idempotencyKey,
            CreateBalanceTransferRequest request
    ) {
        String requestHash =
                RequestHasher.sha256(canonicalRequest(request));

        return idempotencyExecutor.execute(
                IdempotencyScope.CREATE_BALANCE_TRANSFER,
                idempotencyKey,
                requestHash,
                () -> executeBalanceTransfer(request)
        );
    }

    private IdempotencyResult executeBalanceTransfer(
            CreateBalanceTransferRequest request
    ) {
        BalanceTransfer transfer = balanceTransferService.transfer(
                request.sourceBalanceAccountId(),
                request.targetBalanceAccountId(),
                request.amountMinor(),
                request.reference()
        );

        BalanceTransferResponse response =
                BalanceTransferResponse.from(transfer);

        String location =
                "/api/balance-transfers/" + response.id();

        try {
            String responseBody =
                    objectMapper.writeValueAsString(response);

            return IdempotencyResult.firstExecution(
                    201,
                    responseBody,
                    location
            );
        } catch (JacksonException exception) {
            throw new IllegalStateException(
                    "Cannot serialize balance transfer response",
                    exception
            );
        }
    }

    private String canonicalRequest(
            CreateBalanceTransferRequest request
    ) {
        return "source=" + request.sourceBalanceAccountId()
                + "\ntarget=" + request.targetBalanceAccountId()
                + "\namount=" + request.amountMinor()
                + "\nreference=" + request.reference()
                .trim();
    }

}
