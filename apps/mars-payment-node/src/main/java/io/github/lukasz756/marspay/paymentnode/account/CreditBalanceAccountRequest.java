package io.github.lukasz756.marspay.paymentnode.account;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * @deprecated Manual credits are being retired once balances are synchronized from Earth subaccounts.
 */
@Deprecated
public record CreditBalanceAccountRequest(@Positive long amountMinor,

                                          @NotBlank @Size(max = 100) String reference) {
}
