package dev.finbridge.bff.api

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import dev.finbridge.bff.config.SecurityConfig
import dev.finbridge.bff.domain.AccountNotFoundException
import dev.finbridge.bff.domain.AccountOverview
import dev.finbridge.bff.domain.PixTransferResult
import dev.finbridge.bff.domain.PixTransferStatus
import dev.finbridge.bff.pix.PixTransferService
import dev.finbridge.bff.service.AccountOverviewService
import dev.finbridge.bff.util.CorrelationIdWebFilter
import io.mockk.coEvery
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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

@WebFluxTest(controllers = [AccountRestController::class, PixRestController::class])
@Import(SecurityConfig::class, CorrelationIdWebFilter::class, ApiExceptionHandler::class, SecurityAndRestControllerTest.Stubs::class)
@TestPropertySource(properties = ["finbridge.security.jwt-hs256-secret=$TEST_HS256_SECRET"])
class SecurityAndRestControllerTest {

    @Autowired
    private lateinit var webTestClient: WebTestClient

    @Autowired
    private lateinit var overviewService: AccountOverviewService

    @Autowired
    private lateinit var pixTransferService: PixTransferService

    @TestConfiguration
    class Stubs {
        @Bean
        fun accountOverviewService(): AccountOverviewService = mockk()

        @Bean
        fun pixTransferService(): PixTransferService = mockk()
    }

    @Test
    fun `rejects unauthenticated request with 401`() {
        webTestClient.get()
            .uri("/api/v1/accounts/acc-001/overview")
            .exchange()
            .expectStatus().isUnauthorized
    }

    @Test
    fun `rejects token missing required scope with 403`() {
        val token = signJwt("pix:write")
        webTestClient.get()
            .uri("/api/v1/accounts/acc-001/overview")
            .headers { it.setBearerAuth(token) }
            .exchange()
            .expectStatus().isForbidden
    }

    @Test
    fun `allows overview with banking read scope and echoes correlation id`() {
        coEvery { overviewService.getOverview("acc-001") } returns AccountOverview(
            accountId = "acc-001",
            holderName = "Marina Oliveira",
            maskedDocument = "***.456.789-**",
            branchCode = "0001",
            accountNumber = "102938-4",
            balanceCents = 1_245_890L,
            currency = "BRL",
            status = "ACTIVE",
            updatedAt = "2026-01-15T10:30:00Z",
            cards = emptyList(),
            partial = true,
            degradedSections = listOf("cards"),
            cacheStatus = "MISS",
        )

        webTestClient.get()
            .uri("/api/v1/accounts/acc-001/overview")
            .header(CorrelationIdWebFilter.HEADER_NAME, "corr-test-123")
            .headers { it.setBearerAuth(signJwt("banking:read")) }
            .exchange()
            .expectStatus().isOk
            .expectHeader().valueEquals(CorrelationIdWebFilter.HEADER_NAME, "corr-test-123")
            .expectBody()
            .jsonPath("$.accountId").isEqualTo("acc-001")
            .jsonPath("$.partial").isEqualTo(true)
            .jsonPath("$.degradedSections[0]").isEqualTo("cards")
    }

    @Test
    fun `returns RFC 7807 ProblemDetail for missing account`() {
        coEvery { overviewService.getOverview("acc-missing") } throws AccountNotFoundException("acc-missing")

        webTestClient.get()
            .uri("/api/v1/accounts/acc-missing/overview")
            .headers { it.setBearerAuth(signJwt("banking:read")) }
            .exchange()
            .expectStatus().isNotFound
            .expectBody()
            .jsonPath("$.title").isEqualTo("Account not found")
            .jsonPath("$.correlationId").exists()
    }

    @Test
    fun `accepts Pix transfer with pix write scope`() {
        val transferId = UUID.randomUUID()
        coEvery { pixTransferService.requestTransfer(any(), any()) } returns PixTransferResult(
            id = transferId,
            idempotencyKey = "idem-1",
            sourceAccountId = "acc-001",
            maskedDestination = "ma***@example.com",
            amountCents = 5000L,
            currency = "BRL",
            status = PixTransferStatus.PENDING,
            correlationId = "corr-pix-1",
            duplicate = false,
        )

        webTestClient.post()
            .uri("/api/v1/pix/transfers")
            .contentType(MediaType.APPLICATION_JSON)
            .header(CorrelationIdWebFilter.HEADER_NAME, "corr-pix-1")
            .headers { it.setBearerAuth(signJwt("pix:write")) }
            .bodyValue(
                """
                {
                  "idempotencyKey": "idem-1",
                  "sourceAccountId": "acc-001",
                  "destinationKey": "marina@example.com",
                  "amountCents": 5000,
                  "currency": "BRL"
                }
                """.trimIndent(),
            )
            .exchange()
            .expectStatus().isAccepted
            .expectBody()
            .jsonPath("$.id").isEqualTo(transferId.toString())
            .jsonPath("$.maskedDestination").isEqualTo("ma***@example.com")
    }

    @Test
    fun `echoes incoming X-Correlation-Id and generates valid id when omitted`(): Unit {
        coEvery { overviewService.getOverview("acc-001") } returns AccountOverview(
            accountId = "acc-001",
            holderName = "Marina Oliveira",
            maskedDocument = "***.456.789-**",
            branchCode = "0001",
            accountNumber = "102938-4",
            balanceCents = 1_245_890L,
            currency = "BRL",
            status = "ACTIVE",
            updatedAt = "2026-01-15T10:30:00Z",
            cards = emptyList(),
            partial = false,
            degradedSections = emptyList(),
            cacheStatus = "HIT",
        )
        val token = signJwt("banking:read")

        webTestClient.get()
            .uri("/api/v1/accounts/acc-001/overview")
            .header(CorrelationIdWebFilter.HEADER_NAME, "corr-echo-verbatim-42")
            .headers { it.setBearerAuth(token) }
            .exchange()
            .expectStatus().isOk
            .expectHeader().valueEquals(CorrelationIdWebFilter.HEADER_NAME, "corr-echo-verbatim-42")

        val generated = webTestClient.get()
            .uri("/api/v1/accounts/acc-001/overview")
            .headers { it.setBearerAuth(token) }
            .exchange()
            .expectStatus().isOk
            .returnResult(String::class.java)
            .responseHeaders
            .getFirst(CorrelationIdWebFilter.HEADER_NAME)

        assertFalse(generated.isNullOrBlank())
        assertEquals(generated, UUID.fromString(generated).toString())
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
        jwt.sign(MACSigner(TEST_HS256_SECRET))
        return jwt.serialize()
    }
}

private const val TEST_HS256_SECRET = "finbridge-local-unit-test-signing-key-32bytes-min"
