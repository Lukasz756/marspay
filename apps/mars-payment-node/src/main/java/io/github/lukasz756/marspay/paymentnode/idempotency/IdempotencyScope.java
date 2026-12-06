package io.github.lukasz756.marspay.paymentnode.idempotency;

public enum IdempotencyScope {
    CREATE_PAYMENT,
    /**
     * @deprecated Retained for persisted direct transfer idempotency records.
     */
    @Deprecated
    CREATE_BALANCE_TRANSFER,
    /**
     * @deprecated Used for manual credits and retained for their persisted idempotency records.
     */
    @Deprecated
    CREDIT_BALANCE_ACCOUNT,
    REQUEST_PAYMENT_AUTHORIZATION,
    REQUEST_PAYMENT_CAPTURE,
    REQUEST_PAYMENT_CANCEL,
    REQUEST_PAYMENT_REFUND
}