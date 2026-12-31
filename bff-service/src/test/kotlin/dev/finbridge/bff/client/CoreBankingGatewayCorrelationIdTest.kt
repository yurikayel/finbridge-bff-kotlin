package dev.finbridge.bff.client

import dev.finbridge.banking.v1.AccountResponse
import dev.finbridge.banking.v1.AccountServiceGrpcKt
import dev.finbridge.banking.v1.BatchGetCardSummariesRequest
import dev.finbridge.banking.v1.BatchGetCardSummariesResponse
import dev.finbridge.banking.v1.CardServiceGrpcKt
import dev.finbridge.banking.v1.CardSummaryResponse
import dev.finbridge.banking.v1.GetAccountRequest
import dev.finbridge.banking.v1.GetCardSummaryRequest
import dev.finbridge.banking.v1.accountResponse
import dev.finbridge.banking.v1.batchGetCardSummariesResponse
import dev.finbridge.banking.v1.cardInfo
import dev.finbridge.banking.v1.cardSummaryResponse
import dev.finbridge.bff.config.CardResiliencePolicy
import dev.finbridge.bff.metrics.BffMetrics
import dev.finbridge.bff.util.CorrelationIdWebFilter
import io.github.resilience4j.circuitbreaker.CircuitBreaker
import io.github.resilience4j.retry.Retry
import io.github.resilience4j.timelimiter.TimeLimiter
import io.grpc.ManagedChannel
import io.grpc.Metadata
import io.grpc.Server
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.reactor.ReactorContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import org.springframework.mock.web.server.MockServerWebExchange
import reactor.core.publisher.Mono
import reactor.util.context.Context
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

class CoreBankingGatewayCorrelationIdTest {

    @Test
    fun `propagates ReactorContext correlationId verbatim across account cards and batch calls`(): Unit = runBlocking {
        val harness = startHarness()
        try {
            val ctx = ReactorContext(Context.of(CorrelationIdWebFilter.ATTRIBUTE_NAME, "trace-e2e-123"))
            withContext(ctx) {
                val account = harness.gateway.getAccount("acc-001")
                val cards = harness.gateway.getCardsResilient("acc-001")
                val batch = harness.gateway.batchGetCards(listOf("acc-001", "acc-002"))

                assertEquals("acc-001", account.accountId)
                assertFalse(cards.degraded)
                assertEquals(1, cards.cards.size)
                assertEquals(2, batch.size)
            }
            assertEquals(listOf("trace-e2e-123", "trace-e2e-123", "trace-e2e-123"), harness.captured)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `succeeds cleanly without ReactorContext correlationId and sanitizes invalid values`(): Unit = runBlocking {
        val harness = startHarness()
        try {
            assertEquals("acc-001", harness.gateway.getAccount("acc-001").accountId)
            withContext(ReactorContext(Context.of(CorrelationIdWebFilter.ATTRIBUTE_NAME, "   "))) {
                assertFalse(harness.gateway.getCardsResilient("acc-001").degraded)
            }
            val dirty = "trace\r\n\u00e9-" + "x".repeat(200)
            withContext(ReactorContext(Context.of(CorrelationIdWebFilter.ATTRIBUTE_NAME, dirty))) {
                assertEquals(1, harness.gateway.batchGetCards(listOf("acc-001")).size)
            }

            assertEquals(3, harness.captured.size)
            assertEquals(listOf<String?>(null, null), harness.captured.take(2))
            val sanitized = harness.captured.last()!!
            assertTrue(sanitized.startsWith("trace-"))
            assertEquals(CorrelationIdWebFilter.MAX_LENGTH, sanitized.length)
        } finally {
            harness.close()
        }
    }

    @Test
    fun `CorrelationIdWebFilter writes correlationId into Reactor Context`(): Unit {
        val filter = CorrelationIdWebFilter()
        val request = MockServerHttpRequest.get("/api/v1/accounts/acc-001/overview")
            .header(CorrelationIdWebFilter.HEADER_NAME, "trace-filter-99")
            .build()
        val exchange = MockServerWebExchange.from(request)
        var capturedContextId: String? = null

        filter.filter(exchange) {
            Mono.deferContextual { ctx ->
                capturedContextId = ctx.getOrDefault(CorrelationIdWebFilter.ATTRIBUTE_NAME, null)
                Mono.empty()
            }
        }.block()

        assertEquals("trace-filter-99", capturedContextId)
        assertEquals("trace-filter-99", exchange.getAttribute(CorrelationIdWebFilter.ATTRIBUTE_NAME))
        assertEquals("trace-filter-99", exchange.response.headers.getFirst(CorrelationIdWebFilter.HEADER_NAME))
    }

    private fun startHarness(): GatewayHarness {
        val captured = CopyOnWriteArrayList<String?>()
        val interceptor = object : ServerInterceptor {
            override fun <ReqT, RespT> interceptCall(
                call: ServerCall<ReqT, RespT>,
                headers: Metadata,
                next: ServerCallHandler<ReqT, RespT>,
            ): ServerCall.Listener<ReqT> {
                captured += headers.get(CoreBankingGateway.CORRELATION_ID_KEY)
                return next.startCall(call, headers)
            }
        }
        val serverName = InProcessServerBuilder.generateName()
        val server = InProcessServerBuilder.forName(serverName)
            .directExecutor()
            .intercept(interceptor)
            .addService(stubAccountService())
            .addService(stubCardService())
            .build()
            .start()
        val channel = InProcessChannelBuilder.forName(serverName).directExecutor().build()
        val policy = CardResiliencePolicy(
            circuitBreaker = CircuitBreaker.ofDefaults("corrTestCb"),
            retry = Retry.ofDefaults("corrTestRetry"),
            timeLimiter = TimeLimiter.of(Duration.ofMillis(500)),
        )
        val gateway = CoreBankingGateway(
            accountStub = AccountServiceGrpcKt.AccountServiceCoroutineStub(channel),
            cardStub = CardServiceGrpcKt.CardServiceCoroutineStub(channel),
            cardResilience = policy,
            metrics = BffMetrics(SimpleMeterRegistry()),
            deadlineMs = 500L,
        )
        return GatewayHarness(server, channel, gateway, captured)
    }

    private fun stubAccountService() = object : AccountServiceGrpcKt.AccountServiceCoroutineImplBase() {
        override suspend fun getAccount(request: GetAccountRequest): AccountResponse =
            accountResponse { accountId = request.accountId }
    }

    private fun stubCardService() = object : CardServiceGrpcKt.CardServiceCoroutineImplBase() {
        override suspend fun getCardSummary(request: GetCardSummaryRequest): CardSummaryResponse =
            cardSummaryResponse {
                accountId = request.accountId
                cards += cardInfo { cardId = "card-1"; last4 = "4242" }
            }

        override suspend fun batchGetCardSummaries(
            request: BatchGetCardSummariesRequest,
        ): BatchGetCardSummariesResponse = batchGetCardSummariesResponse {
            summaries += request.accountIdsList.map { id ->
                cardSummaryResponse { accountId = id }
            }
        }
    }

    private class GatewayHarness(
        private val server: Server,
        private val channel: ManagedChannel,
        val gateway: CoreBankingGateway,
        val captured: MutableList<String?>,
    ) : AutoCloseable {
        override fun close() {
            channel.shutdownNow()
            server.shutdownNow()
        }
    }
}
