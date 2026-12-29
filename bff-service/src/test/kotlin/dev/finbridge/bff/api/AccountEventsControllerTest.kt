package dev.finbridge.bff.api

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import dev.finbridge.bff.config.SecurityConfig
import dev.finbridge.bff.domain.PixTransferEvent
import dev.finbridge.bff.domain.PixTransferStatus
import dev.finbridge.bff.pix.PixEventHub
import dev.finbridge.bff.util.CorrelationIdWebFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.web.reactive.WebFluxTest
import org.springframework.context.annotation.Import
import org.springframework.core.ParameterizedTypeReference
import org.springframework.http.MediaType
import org.springframework.http.codec.ServerSentEvent
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import reactor.test.StepVerifier
import java.time.Duration
import java.time.Instant
import java.util.Date

@WebFluxTest(controllers = [AccountEventsController::class])
@Import(SecurityConfig::class, CorrelationIdWebFilter::class, ApiExceptionHandler::class, PixEventHub::class)
@TestPropertySource(properties = ["finbridge.security.jwt-hs256-secret=$EVENTS_TEST_HS256_SECRET"])
class AccountEventsControllerTest {

    @Autowired
    private lateinit var webTestClient: WebTestClient

    @Autowired
    private lateinit var eventHub: PixEventHub

    @Test
    fun `rejects unauthenticated SSE request with 401`() {
        webTestClient.get()
            .uri("/api/v1/accounts/acc-001/events")
            .accept(MediaType.TEXT_EVENT_STREAM)
            .exchange()
            .expectStatus().isUnauthorized
    }

    @Test
    fun `rejects SSE request missing banking read scope with 403`() {
        webTestClient.get()
            .uri("/api/v1/accounts/acc-001/events")
            .accept(MediaType.TEXT_EVENT_STREAM)
            .headers { it.setBearerAuth(signJwt("pix:write")) }
            .exchange()
            .expectStatus().isForbidden
    }

    @Test
    fun `rejects blank account id with RFC 7807 400 ProblemDetail`() {
        webTestClient.get()
            .uri("/api/v1/accounts/{id}/events", "   ")
            .accept(MediaType.TEXT_EVENT_STREAM)
            .headers { it.setBearerAuth(signJwt("banking:read")) }
            .exchange()
            .expectStatus().isBadRequest
            .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
            .expectBody()
            .jsonPath("$.title").isEqualTo("Invalid request")
            .jsonPath("$.correlationId").exists()
    }

    @Test
    fun `streams LGPD masked events and isolates accounts`(): Unit = runBlocking {
        val sseType = object : ParameterizedTypeReference<ServerSentEvent<PixTransferEvent>>() {}
        val publisher = launch(Dispatchers.Default) {
            while (isActive) {
                eventHub.publish(sampleEvent("tx-other", "acc-002", "other@example.com", PixTransferStatus.PROCESSED))
                eventHub.publish(sampleEvent("tx-own", "acc-001", "marina@example.com", PixTransferStatus.PROCESSED))
                delay(100L)
            }
        }

        try {
            val flux = webTestClient.get()
                .uri("/api/v1/accounts/acc-001/events")
                .accept(MediaType.TEXT_EVENT_STREAM)
                .headers { it.setBearerAuth(signJwt("banking:read")) }
                .exchange()
                .expectStatus().isOk
                .expectHeader().contentTypeCompatibleWith(MediaType.TEXT_EVENT_STREAM)
                .returnResult(sseType)
                .responseBody

            StepVerifier.create(flux)
                .assertNext { sse ->
                    val data = sse.data()
                    assertNotNull(data)
                    assertEquals("pix-transfer", sse.event())
                    assertEquals("tx-own", sse.id())
                    assertEquals("acc-001", data?.sourceAccountId)
                    assertEquals("ma***@example.com", data?.maskedDestination)
                    assertEquals(PixTransferStatus.PROCESSED, data?.status)
                    assertFalse(data?.maskedDestination?.contains("marina@") == true)
                }
                .thenCancel()
                .verify(Duration.ofSeconds(5))
        } finally {
            publisher.cancel()
        }
    }

    private fun sampleEvent(
        transferId: String,
        accountId: String,
        destination: String,
        status: PixTransferStatus,
    ): PixTransferEvent = PixTransferEvent(
        transferId = transferId,
        idempotencyKey = "idem-$transferId",
        sourceAccountId = accountId,
        maskedDestination = destination,
        amountCents = 15_000L,
        currency = "BRL",
        correlationId = "corr-$transferId",
        status = status,
    )

    private fun signJwt(scope: String): String {
        val now = Instant.now()
        val claims = JWTClaimsSet.Builder()
            .subject("user-demo")
            .claim("scope", scope)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(now.plusSeconds(300)))
            .build()
        val jwt = SignedJWT(JWSHeader(JWSAlgorithm.HS256), claims)
        jwt.sign(MACSigner(EVENTS_TEST_HS256_SECRET))
        return jwt.serialize()
    }
}

private const val EVENTS_TEST_HS256_SECRET = "finbridge-local-sse-test-signing-key-32bytes-min"
