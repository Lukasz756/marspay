package io.github.lukasz756.marspay.paymentnode.idempotency;

import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IdempotencyExecutorTest {

    private static final IdempotencyScope SCOPE =
            IdempotencyScope.CREATE_PAYMENT;

    private static final String KEY = "request-123";
    private static final String HASH = "a".repeat(64);

    @Mock
    private IdempotencyService idempotencyService;

    private IdempotencyExecutor executor;

    @BeforeEach
    void setUp() {
        executor = new IdempotencyExecutor(idempotencyService);
    }

    @Test
    void returnsResultFromFirstExecution() {
        IdempotencyResult expected =
                IdempotencyResult.firstExecution(
                        201,
                        "{\"id\":\"123\"}",
                        "/api/payments/123"
                );

        Supplier<IdempotencyResult> action = () -> expected;

        when(idempotencyService.execute(
                SCOPE,
                KEY,
                HASH,
                action
        )).thenReturn(expected);

        IdempotencyResult result =
                executor.execute(SCOPE, KEY, HASH, action);

        assertThat(result).isSameAs(expected);

        verify(idempotencyService).execute(
                SCOPE,
                KEY,
                HASH,
                action
        );
        verifyNoMoreInteractions(idempotencyService);
    }

    @Test
    void replaysWinnerAfterIdempotencyConstraintConflict() {
        IdempotencyResult replayed =
                new IdempotencyResult(
                        201,
                        "{\"id\":\"123\"}",
                        "/api/payments/123",
                        true
                );

        Supplier<IdempotencyResult> action =
                () -> IdempotencyResult.firstExecution(
                        201,
                        "{}",
                        null
                );

        DataIntegrityViolationException conflict =
                constraintViolation(
                        "uq_idempotency_record_scope_key"
                );

        when(idempotencyService.execute(
                SCOPE,
                KEY,
                HASH,
                action
        )).thenThrow(conflict);

        when(idempotencyService.replayExisting(
                SCOPE,
                KEY,
                HASH
        )).thenReturn(replayed);

        IdempotencyResult result =
                executor.execute(SCOPE, KEY, HASH, action);

        assertThat(result).isSameAs(replayed);
        assertThat(result.replayed()).isTrue();

        verify(idempotencyService).replayExisting(
                SCOPE,
                KEY,
                HASH
        );
    }

    @Test
    void rethrowsUnrelatedConstraintViolation() {
        Supplier<IdempotencyResult> action =
                () -> IdempotencyResult.firstExecution(
                        201,
                        "{}",
                        null
                );

        DataIntegrityViolationException exception =
                constraintViolation(
                        "uq_payment_source_reference"
                );

        when(idempotencyService.execute(
                SCOPE,
                KEY,
                HASH,
                action
        )).thenThrow(exception);

        assertThatThrownBy(
                () -> executor.execute(
                        SCOPE,
                        KEY,
                        HASH,
                        action
                )
        ).isSameAs(exception);

        verifyNoMoreInteractions(idempotencyService);
    }

    private DataIntegrityViolationException constraintViolation(
            String constraintName
    ) {
        ConstraintViolationException hibernateException =
                new ConstraintViolationException(
                        "Unique constraint violation",
                        new SQLException("duplicate key"),
                        constraintName
                );

        return new DataIntegrityViolationException(
                "Data integrity violation",
                hibernateException
        );
    }
}