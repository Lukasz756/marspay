package io.github.lukasz756.marspay.paymentnode.payment;

import io.github.lukasz756.marspay.paymentnode.account.BalanceAccount;
import io.github.lukasz756.marspay.paymentnode.testsupport.AbstractPaymentIT;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BalanceTransferControllerIT extends AbstractPaymentIT {

    @Autowired
    private BalanceTransferRepository balanceTransferRepository;

    @Test
    void createsTransferOnlyOnceWhenRequestIsReplayed() throws Exception {
        PaymentFixture fixture = createPaymentFixture();

        UUID sourceAccountId = fixture.sourceAccount()
                .getId();
        UUID targetAccountId = fixture.targetAccount()
                .getId();

        accountService.creditBalanceAccount(
                sourceAccountId,
                1_000,
                "initial-credit-" + UUID.randomUUID()
        );

        String idempotencyKey =
                "balance-transfer-" + UUID.randomUUID();

        String transferReference =
                "transfer-" + UUID.randomUUID();

        CreateBalanceTransferRequest request =
                new CreateBalanceTransferRequest(
                        sourceAccountId,
                        targetAccountId,
                        300,
                        transferReference
                );

        byte[] requestBody =
                objectMapper.writeValueAsBytes(request);

        long transferCountBefore =
                balanceTransferRepository.count();

        MvcResult firstResult =
                mockMvc.perform(
                                post("/api/balance-transfers")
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
                                "$.sourceBalanceAccountId"
                        ).value(sourceAccountId.toString()))
                        .andExpect(jsonPath(
                                "$.targetBalanceAccountId"
                        ).value(targetAccountId.toString()))
                        .andExpect(jsonPath(
                                "$.amountMinor"
                        ).value(300))
                        .andExpect(jsonPath(
                                "$.currency"
                        ).value("MCR"))
                        .andExpect(jsonPath(
                                "$.reference"
                        ).value(transferReference))
                        .andReturn();

        String firstResponseBody =
                firstResult.getResponse()
                        .getContentAsString();

        BalanceTransferResponse createdTransfer =
                objectMapper.readValue(
                        firstResponseBody,
                        BalanceTransferResponse.class
                );

        String expectedLocation =
                "/api/balance-transfers/" + createdTransfer.id();

        assertThat(firstResult.getResponse()
                           .getHeader(
                                   HttpHeaders.LOCATION
                           )).isEqualTo(expectedLocation);

        assertThat(balanceTransferRepository.count())
                .isEqualTo(transferCountBefore + 1);

        assertBalances(sourceAccountId, targetAccountId);

        MvcResult replayResult =
                mockMvc.perform(
                                post("/api/balance-transfers")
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

        assertThat(replayResult.getResponse()
                           .getContentAsString())
                .isEqualTo(firstResponseBody);

        assertThat(balanceTransferRepository.count())
                .isEqualTo(transferCountBefore + 1);

        assertBalances(sourceAccountId, targetAccountId);
    }

    @Test
    void rejectsReusingIdempotencyKeyWithDifferentTransferData()
            throws Exception {

        PaymentFixture fixture = createPaymentFixture();

        UUID sourceAccountId = fixture.sourceAccount()
                .getId();
        UUID targetAccountId = fixture.targetAccount()
                .getId();

        accountService.creditBalanceAccount(
                sourceAccountId,
                1_000,
                "initial-credit-" + UUID.randomUUID()
        );

        String idempotencyKey =
                "balance-transfer-conflict-" + UUID.randomUUID();

        String transferReference =
                "transfer-conflict-" + UUID.randomUUID();

        CreateBalanceTransferRequest originalRequest =
                new CreateBalanceTransferRequest(
                        sourceAccountId,
                        targetAccountId,
                        300,
                        transferReference
                );

        CreateBalanceTransferRequest changedRequest =
                new CreateBalanceTransferRequest(
                        sourceAccountId,
                        targetAccountId,
                        400,
                        transferReference
                );

        long transferCountBefore =
                balanceTransferRepository.count();

        mockMvc.perform(
                        post("/api/balance-transfers")
                                .header(
                                        "Idempotency-Key",
                                        idempotencyKey
                                )
                                .contentType(
                                        MediaType.APPLICATION_JSON
                                )
                                .content(
                                        objectMapper.writeValueAsBytes(
                                                originalRequest
                                        )
                                )
                )
                .andExpect(status().isCreated());

        mockMvc.perform(
                        post("/api/balance-transfers")
                                .header(
                                        "Idempotency-Key",
                                        idempotencyKey
                                )
                                .contentType(
                                        MediaType.APPLICATION_JSON
                                )
                                .content(
                                        objectMapper.writeValueAsBytes(
                                                changedRequest
                                        )
                                )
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

        assertThat(balanceTransferRepository.count())
                .isEqualTo(transferCountBefore + 1);

        assertBalances(sourceAccountId, targetAccountId);
    }

    @Test
    void processesConcurrentRequestsWithSameIdempotencyKeyOnlyOnce()
            throws Exception {

        PaymentFixture fixture = createPaymentFixture();

        UUID sourceAccountId = fixture.sourceAccount()
                .getId();
        UUID targetAccountId = fixture.targetAccount()
                .getId();

        accountService.creditBalanceAccount(
                sourceAccountId,
                1_000,
                "initial-credit-" + UUID.randomUUID()
        );

        String idempotencyKey =
                "concurrent-transfer-" + UUID.randomUUID();

        CreateBalanceTransferRequest request =
                new CreateBalanceTransferRequest(
                        sourceAccountId,
                        targetAccountId,
                        300,
                        "concurrent-transfer-" + UUID.randomUUID()
                );

        byte[] requestBody =
                objectMapper.writeValueAsBytes(request);

        long transferCountBefore =
                balanceTransferRepository.count();

        ExecutorService threadPool =
                Executors.newFixedThreadPool(2);

        CountDownLatch requestsReady =
                new CountDownLatch(2);

        CountDownLatch startRequests =
                new CountDownLatch(1);

        Callable<MvcResult> requestCall = () -> {
            requestsReady.countDown();

            if (!startRequests.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException(
                        "Timed out waiting to start concurrent requests"
                );
            }

            return mockMvc.perform(
                            post("/api/balance-transfers")
                                    .header(
                                            "Idempotency-Key",
                                            idempotencyKey
                                    )
                                    .contentType(
                                            MediaType.APPLICATION_JSON
                                    )
                                    .content(requestBody)
                    )
                    .andReturn();
        };

        MvcResult firstResult;
        MvcResult secondResult;

        try {
            Future<MvcResult> firstFuture =
                    threadPool.submit(requestCall);

            Future<MvcResult> secondFuture =
                    threadPool.submit(requestCall);

            assertThat(requestsReady.await(
                    5,
                    TimeUnit.SECONDS
            )).isTrue();

            startRequests.countDown();

            firstResult = firstFuture.get(
                    15,
                    TimeUnit.SECONDS
            );

            secondResult = secondFuture.get(
                    15,
                    TimeUnit.SECONDS
            );
        } finally {
            startRequests.countDown();
            threadPool.shutdownNow();
        }

        List<MvcResult> results =
                List.of(firstResult, secondResult);

        assertThat(results)
                .extracting(result ->
                                    result.getResponse()
                                            .getStatus()
                )
                .containsExactlyInAnyOrder(201, 201);

        String firstResponseBody =
                firstResult.getResponse().getContentAsString();

        String secondResponseBody =
                secondResult.getResponse().getContentAsString();

        assertThat(secondResponseBody)
                .isEqualTo(firstResponseBody);

        String firstLocation =
                firstResult.getResponse().getHeader(
                        HttpHeaders.LOCATION
                );

        String secondLocation =
                secondResult.getResponse().getHeader(
                        HttpHeaders.LOCATION
                );

        assertThat(firstLocation).isNotNull();

        assertThat(secondLocation)
                .isEqualTo(firstLocation);

        long replayedResponses =
                results.stream()
                        .map(result ->
                                     result.getResponse()
                                             .getHeader(
                                                     "Idempotent-Replayed"
                                             )
                        )
                        .filter("true"::equals)
                        .count();

        assertThat(replayedResponses).isEqualTo(1);

        assertThat(balanceTransferRepository.count())
                .isEqualTo(transferCountBefore + 1);

        assertBalances(sourceAccountId, targetAccountId);
    }

    private void assertBalances(
            UUID sourceAccountId,
            UUID targetAccountId
    ) {
        BalanceAccount sourceAccount =
                accountService.getBalanceAccount(sourceAccountId);

        BalanceAccount targetAccount =
                accountService.getBalanceAccount(targetAccountId);

        assertThat(sourceAccount.getAvailableBalanceMinor())
                .isEqualTo(700);

        assertThat(targetAccount.getAvailableBalanceMinor())
                .isEqualTo(300);
    }
}