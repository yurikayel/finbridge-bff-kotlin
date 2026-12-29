package dev.finbridge.core

import dev.finbridge.banking.v1.AccountServiceGrpcKt
import dev.finbridge.banking.v1.CardServiceGrpcKt
import dev.finbridge.banking.v1.batchGetCardSummariesRequest
import dev.finbridge.banking.v1.getAccountRequest
import dev.finbridge.banking.v1.getCardSummaryRequest
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class CoreBankingGrpcServerTest {

    @Test
    fun `returns fictional account and cards over real gRPC stub`() = runTest {
        val serverName = InProcessServerBuilder.generateName()
        val server = InProcessServerBuilder.forName(serverName)
            .directExecutor()
            .addService(AccountGrpcService())
            .addService(CardGrpcService())
            .build()
            .start()
        val channel = InProcessChannelBuilder.forName(serverName).directExecutor().build()

        try {
            val accountStub = AccountServiceGrpcKt.AccountServiceCoroutineStub(channel)
            val cardStub = CardServiceGrpcKt.CardServiceCoroutineStub(channel)

            val account = accountStub.getAccount(getAccountRequest { accountId = "acc-001" })
            val cards = cardStub.getCardSummary(getCardSummaryRequest { accountId = "acc-001" })
            val batch = cardStub.batchGetCardSummaries(
                batchGetCardSummariesRequest { accountIds.addAll(listOf("acc-001", "acc-002")) },
            )

            assertEquals("acc-001", account.accountId)
            assertEquals(1_245_890L, account.balanceCents)
            assertEquals("BRL", account.currency)
            assertEquals(2, cards.cardsCount)
            assertEquals(2, batch.summariesCount)
        } finally {
            channel.shutdownNow()
            server.shutdownNow()
        }
    }

    @Test
    fun `propagates NOT_FOUND for unknown account and UNAVAILABLE for injected fault`() = runTest {
        val serverName = InProcessServerBuilder.generateName()
        val server = InProcessServerBuilder.forName(serverName)
            .directExecutor()
            .addService(AccountGrpcService())
            .addService(CardGrpcService(faultInjector = CardFaultInjector.failingWith(Status.UNAVAILABLE)))
            .build()
            .start()
        val channel = InProcessChannelBuilder.forName(serverName).directExecutor().build()

        try {
            val accountStub = AccountServiceGrpcKt.AccountServiceCoroutineStub(channel)
            val cardStub = CardServiceGrpcKt.CardServiceCoroutineStub(channel)

            val notFound = assertThrows(StatusException::class.java) {
                kotlinx.coroutines.runBlocking {
                    accountStub.getAccount(getAccountRequest { accountId = "acc-999" })
                }
            }
            val unavailable = assertThrows(StatusException::class.java) {
                kotlinx.coroutines.runBlocking {
                    cardStub.getCardSummary(getCardSummaryRequest { accountId = "acc-001" })
                }
            }

            assertEquals(Status.Code.NOT_FOUND, notFound.status.code)
            assertEquals(Status.Code.UNAVAILABLE, unavailable.status.code)
        } finally {
            channel.shutdownNow()
            server.shutdownNow()
        }
    }
}
