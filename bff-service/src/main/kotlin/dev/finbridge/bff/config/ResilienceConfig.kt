package dev.finbridge.bff.config

import io.github.resilience4j.circuitbreaker.CircuitBreaker
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig
import io.github.resilience4j.retry.Retry
import io.github.resilience4j.retry.RetryConfig
import io.github.resilience4j.timelimiter.TimeLimiter
import io.github.resilience4j.timelimiter.TimeLimiterConfig
import io.grpc.Status
import io.grpc.StatusException
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Duration

data class CardResiliencePolicy(
    val circuitBreaker: CircuitBreaker,
    val retry: Retry,
    val timeLimiter: TimeLimiter,
)

@Configuration
class ResilienceConfig(
    @Value("\${finbridge.resilience.card-timeout-ms:450}") private val cardTimeoutMs: Long,
    @Value("\${finbridge.resilience.card-failure-rate-threshold:50}") private val failureRateThreshold: Float,
    @Value("\${finbridge.resilience.card-sliding-window-size:6}") private val slidingWindowSize: Int,
    @Value("\${finbridge.resilience.card-minimum-calls:3}") private val minimumCalls: Int,
    @Value("\${finbridge.resilience.card-open-wait-seconds:10}") private val openWaitSeconds: Long,
) {

    @Bean
    fun cardCircuitBreaker(): CircuitBreaker = CircuitBreaker.of(
        "cardService",
        CircuitBreakerConfig.custom()
            .failureRateThreshold(failureRateThreshold)
            .slidingWindowSize(slidingWindowSize)
            .minimumNumberOfCalls(minimumCalls)
            .waitDurationInOpenState(Duration.ofSeconds(openWaitSeconds))
            .permittedNumberOfCallsInHalfOpenState(2)
            .build(),
    )

    @Bean
    fun cardRetry(): Retry = Retry.of(
        "cardService",
        RetryConfig.custom<Any>()
            .maxAttempts(2)
            .waitDuration(Duration.ofMillis(50))
            .retryOnException { ex ->
                ex is StatusException && ex.status.code in setOf(Status.Code.UNAVAILABLE, Status.Code.DEADLINE_EXCEEDED)
            }
            .build(),
    )

    @Bean
    fun cardTimeLimiter(): TimeLimiter = TimeLimiter.of(
        "cardService",
        TimeLimiterConfig.custom()
            .timeoutDuration(Duration.ofMillis(cardTimeoutMs))
            .cancelRunningFuture(true)
            .build(),
    )

    @Bean
    fun cardResiliencePolicy(
        cardCircuitBreaker: CircuitBreaker,
        cardRetry: Retry,
        cardTimeLimiter: TimeLimiter,
    ): CardResiliencePolicy = CardResiliencePolicy(
        circuitBreaker = cardCircuitBreaker,
        retry = cardRetry,
        timeLimiter = cardTimeLimiter,
    )
}
