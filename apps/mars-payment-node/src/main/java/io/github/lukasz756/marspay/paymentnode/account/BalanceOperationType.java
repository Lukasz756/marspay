package io.github.lukasz756.marspay.paymentnode.account;

public enum BalanceOperationType {
    CREDIT,

    /**
     * @deprecated Retained for persisted direct transfer operations.
     */
    @Deprecated
    DEBIT
}