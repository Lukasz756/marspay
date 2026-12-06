package io.github.lukasz756.marspay.paymentnode.payment.exceptions;

import java.util.UUID;

/**
 * @deprecated Used only by the direct balance transfer API.
 */
@Deprecated(forRemoval = true)
public class BalanceTransferNotFoundException extends RuntimeException {

    public BalanceTransferNotFoundException(UUID transferId) {
        super("Balance transfer with id '%s' not found".formatted(transferId));
    }
}