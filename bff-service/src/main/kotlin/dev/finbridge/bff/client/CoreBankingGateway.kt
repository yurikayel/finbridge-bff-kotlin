package dev.finbridge.bff.client

import dev.finbridge.banking.v1.AccountResponse
import dev.finbridge.banking.v1.AccountServiceGrpcKt
import dev.finbridge.banking.v1.CardServiceGrpcKt
import dev.finbridge.banking.v1.batchGetCardSummariesRequest
import dev.finbridge.banking.v1.getAccountRequest
import dev.finbridge.banking.v1.getCardSummaryRequest
import dev.finbridge.bff.domain.AccountNotFoundException
import dev.finbridge.bff.domain.CardSummaryView
import dev.finbridge.bff.metrics.BffMetrics
import io.github.resilience4j.circuitbreaker.CircuitBreaker
import io.github.resilience4j.kotlin.circuitbreaker.executeSuspendFunction
import io.github.resilience4j.kotlin.retry.executeSuspendFunction
import io.github.resilience4j.kotlin.timelimiter.executeSuspendFunction
import io.github.resilience4j.retry.Retry
import io.github.resilience4j.timelimiter.TimeLimiter
import io.grpc.Status
import io.grpc.StatusException
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit

data class CardsFetchResult(
    val cards: List<CardSummaryView>,
    val degraded: Boolean,
)

@Component
class CoreBankingGateway(
    private val accountStub: AccountServiceGrpcKt.AccountServiceCoroutineStub,
    private val cardStub: CardServiceGrpcKt.CardServiceCoroutineStub,
    private val cardCircuitBreaker: CircuitBreaker,
    private val cardRetry: Retry,
    private val cardTimeLimiter: TimeLimiter,
    private val metrics: BffMetrics,
    @Value("\${finbridge.grpc.deadline-ms:800}") private val deadlineMs: Long,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    suspend fun getAccount(accountId: String): AccountResponse = try {
        accountStub
            .withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
            .getAccount(getAccountRequest { this.accountId = accountId })
    } catch (ex: StatusException) {
        if (ex.status.code == Status.Code.NOT_FOUND) throw AccountNotFoundException(accountId)
        throw ex
    }

    suspend fun getCardsResilient(accountId: String): CardsFetchResult = try {
        val cards = cardCircuitBreaker.executeSuspendFunction {
            cardRetry.executeSuspendFunction {
                cardTimeLimiter.executeSuspendFunction {
                    val response = cardStub
                        .withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
                        .getCardSummary(getCardSummaryRequest { this.accountId = accountId })
                    response.cardsList.map { it.toView() }
                }
            }
        }
        CardsFetchResult(cards = cards, degraded = false)
    } catch (ex: Exception) {
        metrics.recordGrpcDegraded("cards")
        logger.warn("CardService degraded for accountId={} reason={}", accountId, ex.javaClass.simpleName)
        CardsFetchResult(cards = emptyList(), degraded = true)
    }

    suspend fun batchGetCards(accountIds: List<String>): Map<String, List<CardSummaryView>> {
        if (accountIds.isEmpty()) return emptyMap()
        return try {
            cardCircuitBreaker.executeSuspendFunction {
                cardTimeLimiter.executeSuspendFunction {
                    val response = cardStub
                        .withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
                        .batchGetCardSummaries(
                            batchGetCardSummariesRequest { this.accountIds.addAll(accountIds) },
                        )
                    response.summariesList.associate { summary ->
                        summary.accountId to summary.cardsList.map { it.toView() }
                    }
                }
            }
        } catch (ex: Exception) {
            metrics.recordGrpcDegraded("cards")
            logger.warn("Batch CardService degraded for {} accounts reason={}", accountIds.size, ex.javaClass.simpleName)
            accountIds.associateWith { emptyList() }
        }
    }

    private fun dev.finbridge.banking.v1.CardInfo.toView() = CardSummaryView(
        cardId = cardId,
        brand = brand,
        last4 = last4,
        status = status,
        limitCents = limitCents,
        usedCents = usedCents,
        currency = currency,
    )
}
