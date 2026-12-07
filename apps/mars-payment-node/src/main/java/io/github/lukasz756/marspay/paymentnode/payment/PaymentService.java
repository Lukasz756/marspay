package io.github.lukasz756.marspay.paymentnode.payment;

import io.github.lukasz756.marspay.paymentnode.account.BalanceAccount;
import io.github.lukasz756.marspay.paymentnode.account.BalanceAccountRepository;
import io.github.lukasz756.marspay.paymentnode.account.exceptions.BalanceAccountNotFoundException;
import io.github.lukasz756.marspay.paymentnode.ledger.LedgerBalanceBucket;
import io.github.lukasz756.marspay.paymentnode.ledger.LedgerService;
import io.github.lukasz756.marspay.paymentnode.ledger.LedgerTransactionType;
import io.github.lukasz756.marspay.paymentnode.outbox.OutboxEventType;
import io.github.lukasz756.marspay.paymentnode.outbox.OutboxService;
import io.github.lukasz756.marspay.paymentnode.payment.exceptions.PaymentAlreadyExistsException;
import io.github.lukasz756.marspay.paymentnode.payment.exceptions.PaymentCurrencyMismatchException;
import io.github.lukasz756.marspay.paymentnode.payment.exceptions.PaymentNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class PaymentService {
    private final PaymentRepository paymentRepository;
    private final BalanceAccountRepository balanceAccountRepository;
    private final PaymentOperationRepository paymentOperationRepository;
    private final LedgerService ledgerService;
    private final OutboxService outboxService;

    PaymentService(PaymentRepository paymentRepository, BalanceAccountRepository balanceAccountRepository,
                   PaymentOperationRepository paymentOperationRepository, LedgerService ledgerService,
                   OutboxService outboxService) {
        this.paymentRepository = paymentRepository;
        this.balanceAccountRepository = balanceAccountRepository;
        this.paymentOperationRepository = paymentOperationRepository;
        this.ledgerService = ledgerService;
        this.outboxService = outboxService;
    }

    @Transactional
    public Payment createPayment(UUID sourceBalanceAccountId, UUID targetBalanceAccountId, long amountMinor,
                                 String reference) {
        BalanceAccount sourceBalanceAccount =
                balanceAccountRepository.findById(sourceBalanceAccountId)
                        .orElseThrow(() -> new BalanceAccountNotFoundException(sourceBalanceAccountId));
        BalanceAccount targetBalanceAccount =
                balanceAccountRepository.findById(targetBalanceAccountId)
                        .orElseThrow(() -> new BalanceAccountNotFoundException(targetBalanceAccountId));
        String sourceCurrency = sourceBalanceAccount.getCurrency();
        String targetCurrency = targetBalanceAccount.getCurrency();


        if (!Objects.equals(sourceCurrency, targetCurrency)) {
            throw new PaymentCurrencyMismatchException(sourceBalanceAccountId, sourceCurrency, targetBalanceAccountId
                    , targetCurrency);
        }

        Payment payment = Payment.create(sourceBalanceAccountId, targetBalanceAccountId, amountMinor, sourceCurrency,
                                         reference);

        if (paymentRepository.existsBySourceBalanceAccountIdAndReference(sourceBalanceAccountId,
                                                                         payment.getReference())) {
            throw new PaymentAlreadyExistsException(sourceBalanceAccountId, payment.getReference());
        }
        Payment savedPayment = paymentRepository.saveAndFlush(payment);

        recordOperation(savedPayment, PaymentOperationType.CREATE);

        outboxService.recordPaymentEvent(savedPayment, OutboxEventType.PAYMENT_CREATED);

        return savedPayment;
    }

    @Transactional
    public Payment requestAuthorization(UUID paymentId) {
        Payment payment = getPaymentForUpdate(paymentId);

        BalanceAccount sourceAccount =
                balanceAccountRepository.findById(payment.getSourceBalanceAccountId())
                        .orElseThrow(() -> new BalanceAccountNotFoundException(payment.getSourceBalanceAccountId()));

        payment.requestAuthorization();
        sourceAccount.reserve(payment.getAmountMinor());

        recordOperation(payment, PaymentOperationType.AUTHORIZATION_REQUESTED);

        ledgerService.recordPaymentMovement(payment.getId(), LedgerTransactionType.PAYMENT_AUTHORIZE,
                                            payment.getCurrency(), payment.getReference(), sourceAccount.getId(),
                                            LedgerBalanceBucket.AVAILABLE,
                                            sourceAccount.getId(), LedgerBalanceBucket.RESERVED,
                                            payment.getAmountMinor());

        outboxService.recordPaymentEvent(payment, OutboxEventType.PAYMENT_AUTHORIZATION_REQUESTED);

        return payment;
    }

    @Transactional
    public Payment confirmAuthorization(UUID paymentId) {
        Payment payment = getPaymentForUpdate(paymentId);
        if (!payment.isAwaitingEarthAuthorization()) {
            return payment;
        }

        payment.confirmAuthorization();

        recordOperation(payment, PaymentOperationType.AUTHORIZATION_CONFIRMED);
        switch (payment.getStatus()) {
            case CAPTURE_PENDING -> outboxService.recordPaymentEvent(payment, OutboxEventType.PAYMENT_CAPTURE_REQUESTED);
            case CANCEL_PENDING -> outboxService.recordPaymentEvent(payment, OutboxEventType.PAYMENT_CANCEL_REQUESTED);
            default -> {
            }
        }

        return payment;
    }

    @Transactional
    public Payment declineAuthorization(UUID paymentId, String processingReason) {
        Payment payment = getPaymentForUpdate(paymentId);
        if (!payment.isAwaitingEarthAuthorization()) {
            return payment;
        }

        payment.declineAuthorization(processingReason);
        recordOperation(payment, PaymentOperationType.AUTHORIZATION_DECLINED, payment.getProcessingReason());

        if (payment.getStatus() == PaymentStatus.CANCELLED) {
            recordOperation(payment, PaymentOperationType.CANCEL_CONFIRMED);
        } else {
            releaseSourceReservation(payment, LedgerTransactionType.PAYMENT_AUTHORIZATION_DECLINED);
        }

        return payment;
    }

    @Transactional(readOnly = true)
    public Payment getPayment(UUID paymentId) {
        return paymentRepository.findById(paymentId)
                .orElseThrow(() -> new PaymentNotFoundException(paymentId));
    }

    @Transactional
    public Payment requestCapture(UUID paymentId) {
        Payment payment = getPaymentForUpdate(paymentId);

        payment.requestCapture();

        recordOperation(payment, PaymentOperationType.CAPTURE_REQUESTED);

        if (!payment.isAwaitingEarthAuthorization()) {
            outboxService.recordPaymentEvent(payment, OutboxEventType.PAYMENT_CAPTURE_REQUESTED);
        }

        return payment;
    }

    @Transactional
    public Payment confirmCapture(UUID paymentId) {
        Payment payment = getPaymentForUpdate(paymentId);
        if (payment.getStatus() != PaymentStatus.CAPTURE_PENDING || payment.isAwaitingEarthAuthorization()) {
            return payment;
        }

        BalanceAccount sourceAccount =
                balanceAccountRepository.findById(payment.getSourceBalanceAccountId())
                        .orElseThrow(() -> new BalanceAccountNotFoundException(payment.getSourceBalanceAccountId()));

        BalanceAccount targetAccount =
                balanceAccountRepository.findById(payment.getTargetBalanceAccountId())
                        .orElseThrow(() -> new BalanceAccountNotFoundException(payment.getTargetBalanceAccountId()));

        payment.confirmCapture();
        sourceAccount.captureReserved(payment.getAmountMinor());
        targetAccount.credit(payment.getAmountMinor());

        recordOperation(payment, PaymentOperationType.CAPTURE_CONFIRMED);

        ledgerService.recordPaymentMovement(payment.getId(), LedgerTransactionType.PAYMENT_CAPTURE,
                                            payment.getCurrency(), payment.getReference(), sourceAccount.getId(),
                                            LedgerBalanceBucket.RESERVED,
                                            targetAccount.getId(), LedgerBalanceBucket.AVAILABLE,
                                            payment.getAmountMinor());

        return payment;
    }

    @Transactional
    public Payment failCapture(UUID paymentId, String processingReason) {
        Payment payment = getPaymentForUpdate(paymentId);
        if (payment.getStatus() != PaymentStatus.CAPTURE_PENDING || payment.isAwaitingEarthAuthorization()) {
            return payment;
        }

        payment.failCapture(processingReason);

        recordOperation(payment, PaymentOperationType.CAPTURE_FAILED, payment.getProcessingReason());
        releaseSourceReservation(payment, LedgerTransactionType.PAYMENT_CAPTURE_FAILED);

        return payment;
    }

    @Transactional
    public Payment requestCancel(UUID paymentId) {
        Payment payment = getPaymentForUpdate(paymentId);

        payment.requestCancel();

        recordOperation(payment, PaymentOperationType.CANCEL_REQUESTED);
        releaseSourceReservation(payment, LedgerTransactionType.PAYMENT_CANCEL);

        if (!payment.isAwaitingEarthAuthorization()) {
            outboxService.recordPaymentEvent(payment, OutboxEventType.PAYMENT_CANCEL_REQUESTED);
        }

        return payment;
    }

    @Transactional
    public Payment confirmCancel(UUID paymentId) {
        Payment payment = getPaymentForUpdate(paymentId);
        if (payment.getStatus() != PaymentStatus.CANCEL_PENDING || payment.isAwaitingEarthAuthorization()) {
            return payment;
        }

        payment.confirmCancel();
        recordOperation(payment, PaymentOperationType.CANCEL_CONFIRMED);

        if (!payment.isCancelReleasedLocally()) {
            releaseSourceReservation(payment, LedgerTransactionType.PAYMENT_CANCEL);
        }

        return payment;
    }

    @Transactional
    public Payment failCancel(UUID paymentId, String processingReason) {
        Payment payment = getPaymentForUpdate(paymentId);
        if (payment.getStatus() != PaymentStatus.CANCEL_PENDING || payment.isAwaitingEarthAuthorization()
                || payment.getProcessingReason() != null) {
            return payment;
        }

        payment.failCancel(processingReason);

        recordOperation(payment, PaymentOperationType.CANCEL_FAILED, payment.getProcessingReason());

        return payment;
    }

    @Transactional
    public Payment requestRefund(UUID paymentId) {
        Payment payment =
                paymentRepository.findById(paymentId)
                        .orElseThrow(() -> new PaymentNotFoundException(paymentId));

        BalanceAccount targetAccount =
                balanceAccountRepository.findById(payment.getTargetBalanceAccountId())
                        .orElseThrow(() -> new BalanceAccountNotFoundException(payment.getTargetBalanceAccountId()));

        payment.requestRefund();

        targetAccount.reserve(payment.getAmountMinor());

        recordOperation(payment, PaymentOperationType.REFUND_REQUESTED);

        outboxService.recordPaymentEvent(payment, OutboxEventType.PAYMENT_REFUND_REQUESTED);

        return payment;
    }

    @Transactional
    public Payment confirmRefund(UUID paymentId) {
        Payment payment =
                paymentRepository.findById(paymentId)
                        .orElseThrow(() -> new PaymentNotFoundException(paymentId));

        BalanceAccount sourceAccount =
                balanceAccountRepository.findById(payment.getSourceBalanceAccountId())
                        .orElseThrow(() -> new BalanceAccountNotFoundException(payment.getSourceBalanceAccountId()));

        BalanceAccount targetAccount =
                balanceAccountRepository.findById(payment.getTargetBalanceAccountId())
                        .orElseThrow(() -> new BalanceAccountNotFoundException(payment.getTargetBalanceAccountId()));

        payment.confirmRefund();
        targetAccount.captureReserved(payment.getAmountMinor());
        sourceAccount.credit(payment.getAmountMinor());

        recordOperation(payment, PaymentOperationType.REFUND_CONFIRMED);

        ledgerService.recordPaymentMovement(payment.getId(), LedgerTransactionType.PAYMENT_REFUND,
                                            payment.getCurrency(), payment.getReference(), targetAccount.getId(),
                                            LedgerBalanceBucket.RESERVED,
                                            sourceAccount.getId(), LedgerBalanceBucket.AVAILABLE,
                                            payment.getAmountMinor());

        return payment;
    }

    @Transactional
    public Payment failRefund(UUID paymentId, String processingReason) {
        Payment payment =
                paymentRepository.findById(paymentId)
                        .orElseThrow(() -> new PaymentNotFoundException(paymentId));

        BalanceAccount targetAccount =
                balanceAccountRepository.findById(payment.getTargetBalanceAccountId())
                        .orElseThrow(() -> new BalanceAccountNotFoundException(payment.getTargetBalanceAccountId()));

        payment.failRefund(processingReason);
        targetAccount.releaseReserved(payment.getAmountMinor());

        recordOperation(payment, PaymentOperationType.REFUND_FAILED, payment.getProcessingReason());

        return payment;
    }

    @Transactional(readOnly = true)
    public List<PaymentOperation> getPaymentOperations(UUID paymentId) {
        if (!paymentRepository.existsById(paymentId)) {
            throw new PaymentNotFoundException(paymentId);
        }

        return paymentOperationRepository.findAllByPaymentIdOrderByCreatedAtAsc(paymentId);
    }

    private Payment getPaymentForUpdate(UUID paymentId) {
        return paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new PaymentNotFoundException(paymentId));
    }

    private void releaseSourceReservation(Payment payment, LedgerTransactionType type) {
        UUID accountId = payment.getSourceBalanceAccountId();
        BalanceAccount sourceAccount = balanceAccountRepository.findById(accountId)
                .orElseThrow(() -> new BalanceAccountNotFoundException(accountId));
        sourceAccount.releaseReserved(payment.getAmountMinor());
        ledgerService.recordPaymentMovement(payment.getId(), type, payment.getCurrency(), payment.getReference(),
                                            accountId, LedgerBalanceBucket.RESERVED,
                                            accountId, LedgerBalanceBucket.AVAILABLE, payment.getAmountMinor());
    }

    private void recordOperation(Payment payment, PaymentOperationType type) {
        PaymentOperation operation = PaymentOperation.record(payment.getId(), type, payment.getAmountMinor());

        paymentOperationRepository.save(operation);
    }

    private void recordOperation(Payment payment, PaymentOperationType type, String processingReason) {
        PaymentOperation operation = PaymentOperation.record(payment.getId(), type, payment.getAmountMinor(),
                                                             processingReason);

        paymentOperationRepository.save(operation);
    }
}
