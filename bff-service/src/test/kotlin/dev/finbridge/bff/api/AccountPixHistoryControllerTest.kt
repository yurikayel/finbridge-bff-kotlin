package dev.finbridge.bff.api

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import dev.finbridge.bff.config.SecurityConfig
import dev.finbridge.bff.domain.PixTransferResult
import dev.finbridge.bff.domain.PixTransferStatus
import dev.finbridge.bff.metrics.BffMetrics
import dev.finbridge.bff.pix.PixKafkaPublisher
import dev.finbridge.bff.pix.PixTransferRepository
import dev.finbridge.bff.pix.PixTransferService
import dev.finbridge.bff.service.AccountOverviewService
import dev.finbridge.bff.util.CorrelationIdWebFilter
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.coEvery
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.reactive.WebFluxTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import java.time.Instant
import java.util.Date
import java.util.UUID

@WebFluxTest(controllers = [AccountRestController::class])
@Import(
    SecurityConfig::class,
    CorrelationIdWebFilter::class,
    ApiExceptionHandler::class,
    AccountPixHistoryControllerTest.TestBeans::class,
)
@TestPropertySource(properties = ["finbridge.security.jwt-hs256-secret=$HISTORY_TEST_HS256_SECRET"])
class AccountPixHistoryControllerTest {

    @Autowired
    private lateinit var webTestClient: WebTestClient

    @Autowired
    private lateinit var repository: PixTransferRepository

    @TestConfiguration
    class TestBeans {
        @Bean
        fun accountOverviewService(): AccountOverviewService = mockk()

        @Bean
        fun pixTransferRepository(): PixTransferRepository = mockk()

        @Bean
        fun pixKafkaPublisher(): PixKafkaPublisher = mockk(relaxed = true)

        @Bean
        fun pixTransferService(
            repository: PixTransferRepository,
            publisher: PixKafkaPublisher,
        ): PixTransferService = PixTransferService(repository, publisher, BffMetrics(SimpleMeterRegistry()))
    }

    @Test
    fun `rejects unauthenticated pix history request with 401`(): Unit {
        webTestClient.get()
            .uri("/api/v1/accounts/acc-001/pix/transfers")
            .exchange()
            .expectStatus().isUnauthorized
    }

    @Test
    fun `rejects pix history request missing banking read scope with 403`(): Unit {
        webTestClient.get()
            .uri("/api/v1/accounts/acc-001/pix/transfers")
            .headers { it.setBearerAuth(signJwt("pix:write")) }
            .exchange()
            .expectStatus().isForbidden
    }

    @Test
    fun `rejects invalid pagination bounds with RFC 7807 400 ProblemDetail`(): Unit {
        val token = signJwt("banking:read")
        listOf("limit=0", "limit=101", "offset=-1").forEach { query ->
            webTestClient.get()
                .uri("/api/v1/accounts/acc-001/pix/transfers?$query")
                .headers { it.setBearerAuth(token) }
                .exchange()
                .expectStatus().isBadRequest
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.title").isEqualTo("Invalid request")
                .jsonPath("$.correlationId").exists()
        }
    }

    @Test
    fun `rejects invalid account id with RFC 7807 400 ProblemDetail`(): Unit {
        webTestClient.get()
            .uri("/api/v1/accounts/{id}/pix/transfers", "bad id!")
            .headers { it.setBearerAuth(signJwt("banking:read")) }
            .exchange()
            .expectStatus().isBadRequest
            .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
            .expectBody()
            .jsonPath("$.title").isEqualTo("Invalid request")
            .jsonPath("$.correlationId").exists()
    }

    @Test
    fun `returns paginated LGPD masked pix transfers with totalCount`(): Unit {
        val txId = UUID.randomUUID()
        coEvery { repository.findBySourceAccountId("acc-001", 10, 5) } returns listOf(
            PixTransferResult(
                id = txId,
                idempotencyKey = "idem-hist-1",
                sourceAccountId = "acc-001",
                maskedDestination = "marina@example.com",
                amountCents = 12_500L,
                currency = "BRL",
                status = PixTransferStatus.PROCESSED,
                correlationId = "corr-hist-1",
                duplicate = false,
            ),
        )
        coEvery { repository.countBySourceAccountId("acc-001") } returns 12L

        webTestClient.get()
            .uri("/api/v1/accounts/acc-001/pix/transfers?limit=10&offset=5")
            .headers { it.setBearerAuth(signJwt("banking:read")) }
            .exchange()
            .expectStatus().isOk
            .expectBody()
            .jsonPath("$.items[0].id").isEqualTo(txId.toString())
            .jsonPath("$.items[0].maskedDestination").isEqualTo("ma***@example.com")
            .jsonPath("$.limit").isEqualTo(10)
            .jsonPath("$.offset").isEqualTo(5)
            .jsonPath("$.totalCount").isEqualTo(12)
    }

    private fun signJwt(scope: String): String {
        val now = Instant.now()
        val claims = JWTClaimsSet.Builder()
            .subject("user-demo")
            .claim("scope", scope)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(300)))
            .build()
        val jwt = SignedJWT(JWSHeader(JWSAlgorithm.HS256), claims)
        jwt.sign(MACSigner(HISTORY_TEST_HS256_SECRET))
        return jwt.serialize()
    }
}

private const val HISTORY_TEST_HS256_SECRET = "finbridge-local-history-test-signing-key-32bytes-min"
