package dev.finbridge.bff.client

import dev.finbridge.banking.v1.AccountServiceGrpcKt
import dev.finbridge.banking.v1.CardServiceGrpcKt
import dev.finbridge.banking.v1.CardSummaryResponse
import dev.finbridge.banking.v1.GetCardSummaryRequest
import dev.finbridge.bff.config.CardResiliencePolicy
import dev.finbridge.bff.metrics.BffMetrics
import io.github.resilience4j.circuitbreaker.CircuitBreaker
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig
import io.github.resilience4j.retry.Retry
import io.github.resilience4j.retry.RetryConfig
import io.github.resilience4j.timelimiter.TimeLimiter
import io.github.resilience4j.timelimiter.TimeLimiterConfig
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration

class CoreBankingGatewayResilienceTest {

    @Test
    fun `degrades gracefully and opens circuit breaker when CardService fails`() = runTest {
        val serverName = InProcessServerBuilder.generateName()
        val server = startFailingCardServer(serverName)
        val channel = InProcessChannelBuilder.forName(serverName).directExecutor().build()
        val (cb, policy) = buildOutageResiliencePolicy()
        val registry = SimpleMeterRegistry()
        val gateway = CoreBankingGateway(
            accountStub = AccountServiceGrpcKt.AccountServiceCoroutineStub(channel),
            cardStub = CardServiceGrpcKt.CardServiceCoroutineStub(channel),
            cardResilience = policy,
            metrics = BffMetrics(registry),
            deadlineMs = 300L,
        )

        try {
            val first = gateway.getCardsResilient("acc-001")
            val second = gateway.getCardsResilient("acc-001")

            assertTrue(first.degraded)
            assertTrue(second.degraded)
            assertTrue(first.cards.isEmpty())
            assertEquals(CircuitBreaker.State.OPEN, cb.state)
            assertEquals(2.0, registry.counter(BffMetrics.GRPC_DEGRADED_METRIC, "section", "cards").count())
        } finally {
            channel.shutdownNow()
            server.shutdownNow()
        }
    }

    private fun startFailingCardServer(serverName: String) =
        InProcessServerBuilder.forName(serverName)
            .directExecutor()
            .addService(
                object : CardServiceGrpcKt.CardServiceCoroutineImplBase() {
                    override suspend fun getCardSummary(request: GetCardSummaryRequest): CardSummaryResponse {
                        throw StatusException(Status.UNAVAILABLE.withDescription("Simulated outage"))
                    }
                },
            )
            .build()
            .start()

    private fun buildOutageResiliencePolicy(): Pair<CircuitBreaker, CardResiliencePolicy> {
        val cb = CircuitBreaker.of(
            "testCard",
            CircuitBreakerConfig.custom()
                .failureRateThreshold(50f)
                .slidingWindowSize(4)
                .minimumNumberOfCalls(2)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .build(),
        )
        val retry = Retry.of(
            "testRetry",
            RetryConfig.custom<Any>().maxAttempts(1).build(),
        )
        val timeLimiter = TimeLimiter.of(
            "testTimeout",
            TimeLimiterConfig.custom().timeoutDuration(Duration.ofMillis(300)).build(),
        )
        return cb to CardResiliencePolicy(cb, retry, timeLimiter)
    }
}
