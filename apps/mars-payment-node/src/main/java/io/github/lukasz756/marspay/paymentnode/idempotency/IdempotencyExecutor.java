package io.github.lukasz756.marspay.paymentnode.idempotency;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.util.function.Supplier;

@Service
public class IdempotencyExecutor {

    private static final String IDEMPOTENCY_CONSTRAINT =
            "uq_idempotency_record_scope_key";

    private final IdempotencyService idempotencyService;

    public IdempotencyExecutor(
            IdempotencyService idempotencyService
    ) {
        this.idempotencyService = idempotencyService;
    }

    public IdempotencyResult execute(
            IdempotencyScope scope,
            String idempotencyKey,
            String requestHash,
            Supplier<IdempotencyResult> action
    ) {
        try {
            return idempotencyService.execute(
                    scope,
                    idempotencyKey,
                    requestHash,
                    action
            );
        } catch (DataIntegrityViolationException exception) {
            if (!isIdempotencyKeyConflict(exception)) {
                throw exception;
            }

            return idempotencyService.replayExisting(
                    scope,
                    idempotencyKey,
                    requestHash
            );
        }
    }

    private boolean isIdempotencyKeyConflict(
            DataIntegrityViolationException exception
    ) {
        Throwable cause = exception;

        while (cause != null) {
            if (cause instanceof ConstraintViolationException violation
                    && IDEMPOTENCY_CONSTRAINT.equals(
                    violation.getConstraintName()
            )) {
                return true;
            }

            cause = cause.getCause();
        }

        return false;
    }
}