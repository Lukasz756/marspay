package io.github.lukasz756.marspay.paymentnode.payment;

public enum PaymentStatus {
    CREATED,

    AUTHORIZATION_PENDING, AUTHORIZED, DECLINED,

    CAPTURE_PENDING, CAPTURED, CAPTURE_FAILED,

    CANCEL_PENDING, CANCELLED,

    REFUND_PENDING, REFUNDED
}