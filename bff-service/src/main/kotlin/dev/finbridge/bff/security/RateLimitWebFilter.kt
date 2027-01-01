package dev.finbridge.bff.security

import com.fasterxml.jackson.databind.ObjectMapper
import dev.finbridge.bff.metrics.BffMetrics
import dev.finbridge.bff.util.CorrelationIdWebFilter
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Mono

/**
 * Applies token-bucket rate limiting strictly to /api/v1 and /graphql routes.
 * Actuator endpoints are always bypassed so probes and scrapes are never throttled.
 * Registered via [dev.finbridge.bff.config.RateLimitConfig] so unrelated @WebFluxTest slices stay isolated.
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
class RateLimitWebFilter(
    private val rateLimiter: RateLimiter,
    private val bffMetrics: BffMetrics,
    private val objectMapper: ObjectMapper,
) : WebFilter {

    override fun filter(exchange: ServerWebExchange, chain: WebFilterChain): Mono<Void> {
        if (!rateLimiter.enabled) return chain.filter(exchange)
        val routeGroup = resolveRouteGroup(exchange.request.path.value()) ?: return chain.filter(exchange)
        val decision = rateLimiter.tryAcquire(clientKey(exchange))
        if (!decision.allowed) {
            return writeTooManyRequests(exchange, decision, routeGroup)
        }
        exchange.response.headers.set(HEADER_LIMIT, decision.limit.toString())
        exchange.response.headers.set(HEADER_REMAINING, decision.remaining.toString())
        return chain.filter(exchange)
    }

    private fun writeTooManyRequests(
        exchange: ServerWebExchange,
        decision: RateLimitDecision,
        routeGroup: String,
    ): Mono<Void> {
        bffMetrics.recordRateLimitRejected(routeGroup)
        val response = exchange.response
        response.statusCode = HttpStatus.TOO_MANY_REQUESTS
        response.headers.contentType = MediaType.APPLICATION_PROBLEM_JSON
        response.headers.set(HEADER_RETRY_AFTER, decision.retryAfterSeconds.toString())
        response.headers.set(HEADER_LIMIT, decision.limit.toString())
        response.headers.set(HEADER_REMAINING, "0")
        val buffer = response.bufferFactory().wrap(buildProblemPayload(exchange, decision.retryAfterSeconds))
        return response.writeWith(Mono.just(buffer))
    }

    private fun buildProblemPayload(exchange: ServerWebExchange, retryAfterSeconds: Long): ByteArray {
        val body = linkedMapOf<String, Any>(
            "type" to PROBLEM_TYPE_429,
            "title" to "Too many requests",
            "status" to HttpStatus.TOO_MANY_REQUESTS.value(),
            "detail" to "Rate limit exceeded. Retry after ${retryAfterSeconds}s.",
            "instance" to exchange.request.path.value(),
        )
        exchange.getAttribute<String>(CorrelationIdWebFilter.ATTRIBUTE_NAME)?.let {
            body["correlationId"] = it
        }
        return objectMapper.writeValueAsBytes(body)
    }

    companion object {
        const val HEADER_LIMIT = "X-RateLimit-Limit"
        const val HEADER_REMAINING = "X-RateLimit-Remaining"
        const val HEADER_RETRY_AFTER = "Retry-After"
        const val UNKNOWN_CLIENT = "unknown"
        const val MAX_KEY_LENGTH = 64
        const val PROBLEM_TYPE_429 = "https://finbridge.example/problems/429"

        fun resolveRouteGroup(path: String): String? = when {
            path == "/actuator" || path.startsWith("/actuator/") -> null
            path == "/graphql" -> "graphql"
            path == "/api/v1" || path.startsWith("/api/v1/") -> "api"
            else -> null
        }

        fun clientKey(exchange: ServerWebExchange): String {
            val raw = exchange.request.remoteAddress?.address?.hostAddress
                ?: exchange.request.remoteAddress?.hostString
            return raw?.trim()
                ?.filter { it.code in 0x21..0x7E }
                ?.take(MAX_KEY_LENGTH)
                ?.takeIf { it.isNotEmpty() }
                ?: UNKNOWN_CLIENT
        }
    }
}
