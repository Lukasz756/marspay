package io.github.lukasz756.marspay.paymentnode.payment;

import io.github.lukasz756.marspay.paymentnode.idempotency.IdempotencyResult;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.UUID;

/**
 * @deprecated Direct balance transfers are being retired. Use the payment lifecycle for sales and refunds.
 */
@Deprecated(forRemoval = true)
@RestController
@RequestMapping("/api/balance-transfers")
public class BalanceTransferController {

    private final BalanceTransferService balanceTransferService;
    private final IdempotentBalanceTransferService idempotentBalanceTransferService;

    BalanceTransferController(BalanceTransferService balanceTransferService,
                              IdempotentBalanceTransferService idempotentBalanceTransferService) {
        this.balanceTransferService = balanceTransferService;
        this.idempotentBalanceTransferService = idempotentBalanceTransferService;
    }

    @PostMapping
    public ResponseEntity<String> createBalanceTransfer(
            @RequestHeader("Idempotency-Key")
            @NotBlank
            @Size(max = 255)
            String idempotencyKey,
            @Valid @RequestBody CreateBalanceTransferRequest request
    ) {
        IdempotencyResult result =
                idempotentBalanceTransferService.createBalanceTransfer(
                        idempotencyKey,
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

    @GetMapping("/{transferId}")
    public ResponseEntity<BalanceTransferResponse> getBalanceTransfer(@PathVariable UUID transferId) {
        BalanceTransfer transfer = balanceTransferService.getBalanceTransfer(transferId);

        return ResponseEntity.ok(BalanceTransferResponse.from(transfer));
    }
}