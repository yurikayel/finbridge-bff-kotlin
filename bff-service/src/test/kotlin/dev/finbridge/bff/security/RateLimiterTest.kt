package dev.finbridge.bff.security

import com.fasterxml.jackson.databind.ObjectMapper
import dev.finbridge.bff.metrics.BffMetrics
import dev.finbridge.bff.util.CorrelationIdWebFilter
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.reactive.server.WebTestClient
import reactor.core.publisher.Mono

class RateLimiterTest {

    @Test
    fun `allows requests up to burst capacity and decrements remaining`(): Unit {
        var nowNanos = 0L
        val limiter = RateLimiter(rps = 2.0, burst = 3, clockNanos = { nowNanos })

        val d1 = limiter.tryAcquire("10.0.0.1")
        val d2 = limiter.tryAcquire("10.0.0.1")
        val d3 = limiter.tryAcquire("10.0.0.1")
        val d4 = limiter.tryAcquire("10.0.0.1")

        assertTrue(d1.allowed)
        assertEquals(2, d1.remaining)
        assertEquals(3, d1.limit)
        assertTrue(d2.allowed)
        assertEquals(1, d2.remaining)
        assertTrue(d3.allowed)
        assertEquals(0, d3.remaining)
        assertFalse(d4.allowed)
        assertEquals(0, d4.remaining)
    }

    @Test
    fun `rejects with Retry-After and refills deterministically via injected clock`(): Unit {
        var nowNanos = 0L
        val limiter = RateLimiter(rps = 2.0, burst = 2, clockNanos = { nowNanos })

        assertTrue(limiter.tryAcquire("client-a").allowed)
        assertTrue(limiter.tryAcquire("client-a").allowed)

        val rejected = limiter.tryAcquire("client-a")
        assertFalse(rejected.allowed)
        assertTrue(rejected.retryAfterSeconds >= 1L)

        // Advance 250ms (0.5 tokens at 2 rps): still rejected.
        nowNanos += 250_000_000L
        assertFalse(limiter.tryAcquire("client-a").allowed)

        // Advance another 250ms (1.0 token total): allowed again.
        nowNanos += 250_000_000L
        val recovered = limiter.tryAcquire("client-a")
        assertTrue(recovered.allowed)
        assertEquals(0, recovered.remaining)
    }

    @Test
    fun `isolates rate limit buckets per client key`(): Unit {
        val limiter = RateLimiter(rps = 1.0, burst = 1, clockNanos = { 0L })

        assertTrue(limiter.tryAcquire("client-a").allowed)
        assertFalse(limiter.tryAcquire("client-a").allowed)
        assertTrue(limiter.tryAcquire("client-b").allowed)
        assertFalse(limiter.tryAcquire("client-b").allowed)
    }

    @Test
    fun `prunes stale entries and evicts LRU keys to stay within maxBuckets`(): Unit {
        var nowNanos = 0L
        val limiter = RateLimiter(
            rps = 1.0,
            burst = 1,
            maxBuckets = 3,
            staleAfterNanos = 10_000_000_000L,
            clockNanos = { nowNanos },
        )

        limiter.tryAcquire("k1")
        nowNanos = 5_000_000_000L
        limiter.tryAcquire("k2")
        limiter.tryAcquire("k3")
        // Refresh k1 so k2 becomes least recently used.
        nowNanos = 6_000_000_000L
        limiter.tryAcquire("k1")
        limiter.tryAcquire("k4")

        assertEquals(3, limiter.trackedBucketCount())
        // k2 was evicted by LRU, so it gets a fresh full bucket even at same timestamp.
        assertTrue(limiter.tryAcquire("k2").allowed)

        // Advance past stale threshold for all previous buckets and add one new key.
        nowNanos = 20_000_000_000L
        limiter.tryAcquire("k-fresh")
        assertEquals(1, limiter.trackedBucketCount())
    }

    @Test
    fun `disables limiting when rps or burst is non-positive`(): Unit {
        val zeroRps = RateLimiter(rps = 0.0, burst = 1, clockNanos = { 0L })
        val zeroBurst = RateLimiter(rps = 10.0, burst = 0, clockNanos = { 0L })

        assertFalse(zeroRps.enabled)
        assertFalse(zeroBurst.enabled)
        repeat(5) {
            assertTrue(zeroRps.tryAcquire("client").allowed)
            assertTrue(zeroBurst.tryAcquire("client").allowed)
        }
    }

    @Test
    fun `web filter returns rate limit headers and RFC 7807 429 with metric increment`(): Unit {
        val registry = SimpleMeterRegistry()
        val client = buildClient(RateLimiter(rps = 1.0, burst = 2, clockNanos = { 0L }), registry)

        client.get().uri("/api/v1/accounts/acc-001/overview")
            .header(CorrelationIdWebFilter.HEADER_NAME, "corr-rl-1")
            .exchange()
            .expectStatus().isOk
            .expectHeader().valueEquals(RateLimitWebFilter.HEADER_LIMIT, "2")
            .expectHeader().valueEquals(RateLimitWebFilter.HEADER_REMAINING, "1")

        client.get().uri("/api/v1/accounts/acc-001/overview")
            .exchange()
            .expectStatus().isOk
            .expectHeader().valueEquals(RateLimitWebFilter.HEADER_REMAINING, "0")

        client.get().uri("/api/v1/accounts/acc-001/overview")
            .header(CorrelationIdWebFilter.HEADER_NAME, "corr-rl-429")
            .exchange()
            .expectStatus().isEqualTo(HttpStatus.TOO_MANY_REQUESTS)
            .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)
            .expectHeader().valueEquals(RateLimitWebFilter.HEADER_LIMIT, "2")
            .expectHeader().valueEquals(RateLimitWebFilter.HEADER_REMAINING, "0")
            .expectHeader().valueEquals(RateLimitWebFilter.HEADER_RETRY_AFTER, "1")
            .expectBody()
            .jsonPath("$.type").isEqualTo(RateLimitWebFilter.PROBLEM_TYPE_429)
            .jsonPath("$.status").isEqualTo(429)
            .jsonPath("$.title").isEqualTo("Too many requests")
            .jsonPath("$.correlationId").isEqualTo("corr-rl-429")

        val rejected = registry.find(BffMetrics.RATE_LIMIT_REJECTED_METRIC)
            .tag("route", "api")
            .counter()?.count() ?: 0.0
        assertEquals(1.0, rejected)
    }

    @Test
    fun `web filter limits graphql and strictly bypasses actuator health liveness`(): Unit {
        val registry = SimpleMeterRegistry()
        val client = buildClient(RateLimiter(rps = 1.0, burst = 1, clockNanos = { 0L }), registry)

        client.post().uri("/graphql").exchange().expectStatus().isOk
        client.post().uri("/graphql").exchange().expectStatus().isEqualTo(HttpStatus.TOO_MANY_REQUESTS)

        repeat(3) {
            client.get().uri("/actuator/health/liveness")
                .exchange()
                .expectStatus().isOk
                .expectHeader().doesNotExist(RateLimitWebFilter.HEADER_LIMIT)
        }

        val graphqlRejected = registry.find(BffMetrics.RATE_LIMIT_REJECTED_METRIC)
            .tag("route", "graphql")
            .counter()?.count() ?: 0.0
        assertEquals(1.0, graphqlRejected)
    }

    private fun buildClient(limiter: RateLimiter, registry: SimpleMeterRegistry): WebTestClient {
        val filter = RateLimitWebFilter(limiter, BffMetrics(registry), ObjectMapper())
        return WebTestClient.bindToWebHandler { exchange ->
            exchange.response.statusCode = HttpStatus.OK
            Mono.empty()
        }.webFilter(CorrelationIdWebFilter(), filter).build()
    }
}
