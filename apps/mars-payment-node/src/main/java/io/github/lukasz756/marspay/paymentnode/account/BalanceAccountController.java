package io.github.lukasz756.marspay.paymentnode.account;

import io.github.lukasz756.marspay.paymentnode.idempotency.IdempotencyResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
public class BalanceAccountController {

    private final AccountService accountService;
    private final IdempotentBalanceCreditService idempotentBalanceCreditService;

    public BalanceAccountController(
            AccountService accountService,
            IdempotentBalanceCreditService idempotentBalanceCreditService
    ) {
        this.accountService = accountService;
        this.idempotentBalanceCreditService =
                idempotentBalanceCreditService;
    }

    @PostMapping("/api/account-holders/{accountHolderId}/balance-accounts")
    public ResponseEntity<BalanceAccountResponse> openBalanceAccount(@PathVariable UUID accountHolderId,
                                                                     @Valid @RequestBody OpenBalanceAccountRequest request) {
        BalanceAccount balanceAccount = accountService.openBalanceAccount(accountHolderId, request.currency());

        BalanceAccountResponse response = BalanceAccountResponse.from(balanceAccount);

        URI location = URI.create("/api/balance-accounts/" + response.id());

        return ResponseEntity.created(location)
                .body(response);
    }

    @GetMapping("/api/balance-accounts/{balanceAccountId}")
    public ResponseEntity<BalanceAccountResponse> getBalanceAccount(@PathVariable UUID balanceAccountId) {
        BalanceAccount balanceAccount = accountService.getBalanceAccount(balanceAccountId);

        return ResponseEntity.ok(BalanceAccountResponse.from(balanceAccount));
    }

    @GetMapping("/api/account-holders/{accountHolderId}/balance-accounts")
    public ResponseEntity<List<BalanceAccountResponse>> getBalanceAccounts(@PathVariable UUID accountHolderId) {
        List<BalanceAccountResponse> response =
                accountService.getBalanceAccounts(accountHolderId)
                        .stream()
                        .map(BalanceAccountResponse::from)
                        .toList();

        return ResponseEntity.ok(response);
    }

    /**
     * @deprecated Manual credits are being retired once balances are synchronized from Earth subaccounts.
     */
    @Deprecated
    @PostMapping("/api/balance-accounts/{balanceAccountId}/credits")
    public ResponseEntity<String> creditBalanceAccount(
            @PathVariable UUID balanceAccountId,
            @RequestHeader("Idempotency-Key")
            @NotBlank
            @Size(max = 255)
            String idempotencyKey,
            @Valid @RequestBody CreditBalanceAccountRequest request
    ) {

        IdempotencyResult result =
                idempotentBalanceCreditService.creditBalanceAccount(
                        idempotencyKey,
                        balanceAccountId,
                        request
                );

        ResponseEntity.BodyBuilder responseBuilder =
                ResponseEntity.status(result.responseStatus())
                        .contentType(MediaType.APPLICATION_JSON);

        if (result.responseLocation() != null) {
            responseBuilder.location(
                    URI.create(result.responseLocation())
            );
        }

        if (result.replayed()) {
            responseBuilder.header(
                    "Idempotent-Replayed",
                    "true"
            );
        }

        return responseBuilder.body(result.responseBody());
    }

    /**
     * @deprecated Retained to read historical manual credits and direct balance transfers.
     */
    @Deprecated
    @GetMapping("/api/balance-accounts/{balanceAccountId}/operations")
    public ResponseEntity<List<BalanceOperationResponse>> getBalanceOperations(@PathVariable UUID balanceAccountId) {
        List<BalanceOperationResponse> response =
                accountService.getBalanceOperations(balanceAccountId)
                        .stream()
                        .map(BalanceOperationResponse::from)
                        .toList();

        return ResponseEntity.ok(response);
    }

}
