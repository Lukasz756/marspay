package io.github.lukasz756.marspay.paymentnode.payment;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

/**
 * @deprecated Direct balance transfers are being retired. Use the payment lifecycle for sales and refunds.
 */
@Deprecated(forRemoval = true)
public interface BalanceTransferRepository extends JpaRepository<BalanceTransfer, UUID> {

    boolean existsBySourceBalanceAccountIdAndReference(UUID sourceBalanceAccountId, String reference);
}
