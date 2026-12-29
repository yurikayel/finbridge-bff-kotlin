package dev.finbridge.core

import dev.finbridge.banking.v1.BatchGetCardSummariesRequest
import dev.finbridge.banking.v1.BatchGetCardSummariesResponse
import dev.finbridge.banking.v1.CardInfo
import dev.finbridge.banking.v1.CardServiceGrpcKt
import dev.finbridge.banking.v1.CardSummaryResponse
import dev.finbridge.banking.v1.GetCardSummaryRequest
import dev.finbridge.banking.v1.batchGetCardSummariesResponse
import dev.finbridge.banking.v1.cardSummaryResponse
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.delay

/**
 * Seam allowing controlled fault or latency injection for resilience testing.
 */
fun interface CardFaultInjector {
    suspend fun beforeLookup(accountId: String)

    companion object {
        val NONE: CardFaultInjector = CardFaultInjector { }

        fun failingWith(status: Status): CardFaultInjector = CardFaultInjector {
            throw StatusException(status)
        }

        fun delaying(delayMillis: Long): CardFaultInjector = CardFaultInjector {
            if (delayMillis > 0) delay(delayMillis)
        }
    }
}

class CardGrpcService(
    private val cardsByAccount: Map<String, List<CardInfo>> = CoreBankingData.cardsByAccount,
    private val faultInjector: CardFaultInjector = CardFaultInjector.NONE,
) : CardServiceGrpcKt.CardServiceCoroutineImplBase() {

    override suspend fun getCardSummary(request: GetCardSummaryRequest): CardSummaryResponse {
        val accountId = request.accountId.trim()
        if (accountId.isEmpty()) {
            throw StatusException(Status.INVALID_ARGUMENT.withDescription("account_id must not be blank"))
        }
        faultInjector.beforeLookup(accountId)
        return cardSummaryResponse {
            this.accountId = accountId
            cards.addAll(cardsByAccount[accountId].orEmpty())
        }
    }

    override suspend fun batchGetCardSummaries(
        request: BatchGetCardSummariesRequest,
    ): BatchGetCardSummariesResponse {
        val uniqueIds = request.accountIdsList.map(String::trim).filter(String::isNotEmpty).distinct()
        uniqueIds.forEach { faultInjector.beforeLookup(it) }
        return batchGetCardSummariesResponse {
            summaries.addAll(
                uniqueIds.map { id ->
                    cardSummaryResponse {
                        accountId = id
                        cards.addAll(cardsByAccount[id].orEmpty())
                    }
                },
            )
        }
    }
}
