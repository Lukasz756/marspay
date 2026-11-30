package io.github.lukasz756.marspay.paymentnode.payment;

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
@RequestMapping("/api/payments")
public class PaymentController {

    private final PaymentService paymentService;
    private final IdempotentPaymentCreationService paymentCreationService;
    private final IdempotentPaymentCommandService paymentCommandService;

    public PaymentController(
            PaymentService paymentService,
            IdempotentPaymentCreationService paymentCreationService,
            IdempotentPaymentCommandService paymentCommandService
    ) {
        this.paymentService = paymentService;
        this.paymentCreationService = paymentCreationService;
        this.paymentCommandService = paymentCommandService;
    }

    @PostMapping
    public ResponseEntity<String> createPayment(@RequestHeader("Idempotency-Key") @NotBlank @Size(max = 255) String idempotencyKey,

                                                @Valid @RequestBody CreatePaymentRequest request) {
        IdempotencyResult result =
                paymentCreationService.createPayment(
                        idempotencyKey,
                        request
                );

        return idempotentResponse(result);
    }

    @GetMapping("/{paymentId}")
    public ResponseEntity<PaymentResponse> getPayment(@PathVariable UUID paymentId) {
        Payment payment = paymentService.getPayment(paymentId);

        return ResponseEntity.ok(PaymentResponse.from(payment));
    }

    @PostMapping("/{paymentId}/authorize")
    public ResponseEntity<String> requestAuthorization(
            @PathVariable UUID paymentId,
            @RequestHeader("Idempotency-Key")
            @NotBlank
            @Size(max = 255)
            String idempotencyKey
    ) {
        return idempotentResponse(
                paymentCommandService.requestAuthorization(
                        idempotencyKey,
                        paymentId
                )
        );
    }

    @PostMapping("/{paymentId}/capture")
    public ResponseEntity<String> requestCapture(
            @PathVariable UUID paymentId,
            @RequestHeader("Idempotency-Key")
            @NotBlank
            @Size(max = 255)
            String idempotencyKey
    ) {
        return idempotentResponse(
                paymentCommandService.requestCapture(
                        idempotencyKey,
                        paymentId
                )
        );
    }

    @PostMapping("/{paymentId}/cancel")
    public ResponseEntity<String> requestCancel(
            @PathVariable UUID paymentId,
            @RequestHeader("Idempotency-Key")
            @NotBlank
            @Size(max = 255)
            String idempotencyKey
    ) {
        return idempotentResponse(
                paymentCommandService.requestCancel(
                        idempotencyKey,
                        paymentId
                )
        );
    }

    @PostMapping("/{paymentId}/refund")
    public ResponseEntity<String> requestRefund(
            @PathVariable UUID paymentId,
            @RequestHeader("Idempotency-Key")
            @NotBlank
            @Size(max = 255)
            String idempotencyKey
    ) {
        return idempotentResponse(
                paymentCommandService.requestRefund(
                        idempotencyKey,
                        paymentId
                )
        );
    }

    @GetMapping("/{paymentId}/operations")
    public ResponseEntity<List<PaymentOperationResponse>> getPaymentOperations(@PathVariable UUID paymentId) {
        List<PaymentOperationResponse> response =
                paymentService.getPaymentOperations(paymentId)
                        .stream()
                        .map(PaymentOperationResponse::from)
                        .toList();

        return ResponseEntity.ok(response);
    }

    private ResponseEntity<String> idempotentResponse(
            IdempotencyResult result
    ) {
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
}