package dev.finbridge.bff.config

import com.fasterxml.jackson.databind.ObjectMapper
import dev.finbridge.bff.metrics.BffMetrics
import dev.finbridge.bff.security.RateLimitWebFilter
import dev.finbridge.bff.security.RateLimiter
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order

@Configuration
class RateLimitConfig {

    @Bean
    fun rateLimiter(
        @Value("\${finbridge.rate-limit.rps:${RateLimiter.DEFAULT_RPS}}") rps: Double,
        @Value("\${finbridge.rate-limit.burst:${RateLimiter.DEFAULT_BURST}}") burst: Int,
    ): RateLimiter = RateLimiter(rps = rps, burst = burst)

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE + 1)
    fun rateLimitWebFilter(
        rateLimiter: RateLimiter,
        bffMetrics: BffMetrics,
        objectMapper: ObjectMapper,
    ): RateLimitWebFilter = RateLimitWebFilter(rateLimiter, bffMetrics, objectMapper)
}
