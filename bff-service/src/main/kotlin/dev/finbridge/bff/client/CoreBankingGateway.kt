package dev.finbridge.bff.client

import dev.finbridge.banking.v1.AccountResponse
import dev.finbridge.banking.v1.AccountServiceGrpcKt
import dev.finbridge.banking.v1.CardServiceGrpcKt
import dev.finbridge.banking.v1.batchGetCardSummariesRequest
import dev.finbridge.banking.v1.getAccountRequest
import dev.finbridge.banking.v1.getCardSummaryRequest
import dev.finbridge.bff.config.CardResiliencePolicy
import dev.finbridge.bff.domain.AccountNotFoundException
import dev.finbridge.bff.domain.CardSummaryView
import dev.finbridge.bff.metrics.BffMetrics
import dev.finbridge.bff.util.CorrelationIdWebFilter
import io.github.resilience4j.kotlin.circuitbreaker.executeSuspendFunction
import io.github.resilience4j.kotlin.retry.executeSuspendFunction
import io.github.resilience4j.kotlin.timelimiter.executeSuspendFunction
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.stub.AbstractStub
import io.grpc.stub.MetadataUtils
import kotlinx.coroutines.reactor.ReactorContext
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class CardsFetchResult(
    val cards: List<CardSummaryView>,
    val degraded: Boolean,
)

@Component
class CoreBankingGateway(
    private val accountStub: AccountServiceGrpcKt.AccountServiceCoroutineStub,
    private val cardStub: CardServiceGrpcKt.CardServiceCoroutineStub,
    private val cardResilience: CardResiliencePolicy,
    private val metrics: BffMetrics,
    @Value("\${finbridge.grpc.deadline-ms:800}") private val deadlineMs: Long,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    suspend fun getAccount(accountId: String): AccountResponse = try {
        accountStub.prepareStub()
            .getAccount(getAccountRequest { this.accountId = accountId })
    } catch (ex: StatusException) {
        if (ex.status.code == Status.Code.NOT_FOUND) throw AccountNotFoundException(accountId)
        throw ex
    }

    suspend fun getCardsResilient(accountId: String): CardsFetchResult = try {
        val cards = cardResilience.circuitBreaker.executeSuspendFunction {
            cardResilience.retry.executeSuspendFunction {
                cardResilience.timeLimiter.executeSuspendFunction {
                    val response = cardStub.prepareStub()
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
            cardResilience.circuitBreaker.executeSuspendFunction {
                cardResilience.timeLimiter.executeSuspendFunction {
                    val response = cardStub.prepareStub()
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

    private suspend fun <S : AbstractStub<S>> S.prepareStub(): S {
        val withDeadline = withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
        val rawId = coroutineContext[ReactorContext]?.context
            ?.getOrDefault<Any?>(CorrelationIdWebFilter.ATTRIBUTE_NAME, null) as? String
        val correlationId = CorrelationIdWebFilter.sanitize(rawId) ?: return withDeadline
        val metadata = Metadata().apply { put(CORRELATION_ID_KEY, correlationId) }
        return withDeadline.withInterceptors(MetadataUtils.newAttachHeadersInterceptor(metadata))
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

    companion object {
        val CORRELATION_ID_KEY: Metadata.Key<String> =
            Metadata.Key.of("x-correlation-id", Metadata.ASCII_STRING_MARSHALLER)
    }
}
