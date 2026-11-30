package io.github.lukasz756.marspay.paymentnode.account;

import io.github.lukasz756.marspay.paymentnode.testsupport.AbstractPaymentIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BalanceCreditControllerIT extends AbstractPaymentIT {

    @Autowired
    private BalanceOperationRepository balanceOperationRepository;

    @Test
    void creditsBalanceOnlyOnceWhenRequestIsReplayed()
            throws Exception {

        PaymentFixture fixture = createPaymentFixture();

        UUID balanceAccountId =
                fixture.sourceAccount().getId();

        String idempotencyKey =
                "balance-credit-" + UUID.randomUUID();

        String creditReference =
                "credit-" + UUID.randomUUID();

        CreditBalanceAccountRequest request =
                new CreditBalanceAccountRequest(
                        500,
                        creditReference
                );

        byte[] requestBody =
                objectMapper.writeValueAsBytes(request);

        long operationCountBefore =
                balanceOperationRepository.count();

        MvcResult firstResult =
                mockMvc.perform(
                                post(
                                        "/api/balance-accounts/{id}/credits",
                                        balanceAccountId
                                )
                                        .header(
                                                "Idempotency-Key",
                                                idempotencyKey
                                        )
                                        .contentType(
                                                MediaType.APPLICATION_JSON
                                        )
                                        .content(requestBody)
                        )
                        .andExpect(status().isCreated())
                        .andExpect(content().contentType(
                                MediaType.APPLICATION_JSON
                        ))
                        .andExpect(header().exists(
                                HttpHeaders.LOCATION
                        ))
                        .andExpect(header().doesNotExist(
                                "Idempotent-Replayed"
                        ))
                        .andExpect(jsonPath("$.id").isNotEmpty())
                        .andExpect(jsonPath(
                                "$.balanceAccountId"
                        ).value(balanceAccountId.toString()))
                        .andExpect(jsonPath(
                                "$.type"
                        ).value("CREDIT"))
                        .andExpect(jsonPath(
                                "$.amountMinor"
                        ).value(500))
                        .andExpect(jsonPath(
                                "$.reference"
                        ).value(creditReference))
                        .andExpect(jsonPath(
                                "$.availableBalanceAfterMinor"
                        ).value(500))
                        .andExpect(jsonPath(
                                "$.reservedBalanceAfterMinor"
                        ).value(0))
                        .andReturn();

        String firstResponseBody =
                firstResult.getResponse().getContentAsString();

        BalanceOperationResponse createdOperation =
                objectMapper.readValue(
                        firstResponseBody,
                        BalanceOperationResponse.class
                );

        String expectedLocation =
                "/api/balance-operations/"
                        + createdOperation.id();

        assertThat(firstResult.getResponse().getHeader(
                HttpHeaders.LOCATION
        )).isEqualTo(expectedLocation);

        assertThat(balanceOperationRepository.count())
                .isEqualTo(operationCountBefore + 1);

        assertBalance(balanceAccountId, 500);

        MvcResult replayResult =
                mockMvc.perform(
                                post(
                                        "/api/balance-accounts/{id}/credits",
                                        balanceAccountId
                                )
                                        .header(
                                                "Idempotency-Key",
                                                idempotencyKey
                                        )
                                        .contentType(
                                                MediaType.APPLICATION_JSON
                                        )
                                        .content(requestBody)
                        )
                        .andExpect(status().isCreated())
                        .andExpect(header().string(
                                HttpHeaders.LOCATION,
                                expectedLocation
                        ))
                        .andExpect(header().string(
                                "Idempotent-Replayed",
                                "true"
                        ))
                        .andReturn();

        assertThat(replayResult.getResponse().getContentAsString())
                .isEqualTo(firstResponseBody);

        assertThat(balanceOperationRepository.count())
                .isEqualTo(operationCountBefore + 1);

        assertBalance(balanceAccountId, 500);
    }

    @Test
    void rejectsReusingIdempotencyKeyForDifferentBalanceAccount()
            throws Exception {

        PaymentFixture fixture = createPaymentFixture();

        UUID firstAccountId =
                fixture.sourceAccount().getId();

        UUID secondAccountId =
                fixture.targetAccount().getId();

        String idempotencyKey =
                "balance-credit-account-conflict-"
                        + UUID.randomUUID();

        CreditBalanceAccountRequest request =
                new CreditBalanceAccountRequest(
                        500,
                        "credit-account-conflict-"
                                + UUID.randomUUID()
                );

        byte[] requestBody =
                objectMapper.writeValueAsBytes(request);

        long operationCountBefore =
                balanceOperationRepository.count();

        mockMvc.perform(
                        post(
                                "/api/balance-accounts/{id}/credits",
                                firstAccountId
                        )
                                .header(
                                        "Idempotency-Key",
                                        idempotencyKey
                                )
                                .contentType(
                                        MediaType.APPLICATION_JSON
                                )
                                .content(requestBody)
                )
                .andExpect(status().isCreated());

        mockMvc.perform(
                        post(
                                "/api/balance-accounts/{id}/credits",
                                secondAccountId
                        )
                                .header(
                                        "Idempotency-Key",
                                        idempotencyKey
                                )
                                .contentType(
                                        MediaType.APPLICATION_JSON
                                )
                                .content(requestBody)
                )
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(
                        MediaType.APPLICATION_PROBLEM_JSON
                ))
                .andExpect(jsonPath("$.status").value(409))
                .andExpect(jsonPath("$.title").value(
                        "Idempotency key conflict"
                ))
                .andExpect(jsonPath("$.detail").value(
                        "Idempotency key '"
                                + idempotencyKey
                                + "' was already used with different request data"
                ));

        assertThat(balanceOperationRepository.count())
                .isEqualTo(operationCountBefore + 1);

        assertBalance(firstAccountId, 500);
        assertBalance(secondAccountId, 0);
    }

    private void assertBalance(
            UUID balanceAccountId,
            long expectedAvailableBalance
    ) {
        BalanceAccount balanceAccount =
                accountService.getBalanceAccount(balanceAccountId);

        assertThat(balanceAccount.getAvailableBalanceMinor())
                .isEqualTo(expectedAvailableBalance);

        assertThat(balanceAccount.getReservedBalanceMinor())
                .isZero();
    }
}