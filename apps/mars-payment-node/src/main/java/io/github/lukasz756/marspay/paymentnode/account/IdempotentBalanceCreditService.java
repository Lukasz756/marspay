package io.github.lukasz756.marspay.paymentnode.account;

import io.github.lukasz756.marspay.paymentnode.idempotency.*;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.util.UUID;

/**
 * @deprecated Manual credits are being retired once balances are synchronized from Earth subaccounts.
 */
@Deprecated
@Service
public class IdempotentBalanceCreditService {

    private final AccountService accountService;
    private final IdempotencyExecutor idempotencyExecutor;
    private final ObjectMapper objectMapper;

    public IdempotentBalanceCreditService(
            AccountService accountService,
            IdempotencyExecutor idempotencyExecutor,
            ObjectMapper objectMapper
    ) {
        this.accountService = accountService;
        this.idempotencyExecutor = idempotencyExecutor;
        this.objectMapper = objectMapper;
    }

    public IdempotencyResult creditBalanceAccount(
            String idempotencyKey,
            UUID balanceAccountId,
            CreditBalanceAccountRequest request
    ) {
        String requestHash = RequestHasher.sha256(
                canonicalRequest(balanceAccountId, request)
        );

        return idempotencyExecutor.execute(
                IdempotencyScope.CREDIT_BALANCE_ACCOUNT,
                idempotencyKey,
                requestHash,
                () -> executeCreditBalanceAccount(
                        balanceAccountId,
                        request
                )
        );
    }

    private IdempotencyResult executeCreditBalanceAccount(
            UUID balanceAccountId,
            CreditBalanceAccountRequest request
    ) {
        BalanceOperation operation =
                accountService.creditBalanceAccount(
                        balanceAccountId,
                        request.amountMinor(),
                        request.reference()
                );

        BalanceOperationResponse response =
                BalanceOperationResponse.from(operation);

        String location =
                "/api/balance-operations/" + response.id();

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
                    "Cannot serialize balance credit response",
                    exception
            );
        }
    }

    private String canonicalRequest(
            UUID balanceAccountId,
            CreditBalanceAccountRequest request
    ) {
        return "balanceAccountId=" + balanceAccountId
                + "\namount=" + request.amountMinor()
                + "\nreference=" + request.reference()
                .trim();
    }
}