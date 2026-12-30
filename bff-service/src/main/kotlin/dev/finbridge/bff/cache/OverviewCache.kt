package dev.finbridge.bff.cache

import com.fasterxml.jackson.databind.ObjectMapper
import dev.finbridge.bff.domain.AccountOverview
import dev.finbridge.bff.metrics.BffMetrics
import kotlinx.coroutines.reactor.awaitSingleOrNull
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * Reactive Redis cache with fail-open semantics: cache outages never block core banking reads.
 */
@Component
class OverviewCache(
    private val redisTemplate: ReactiveStringRedisTemplate,
    private val objectMapper: ObjectMapper,
    private val metrics: BffMetrics,
    @Value("\${finbridge.cache.overview-ttl-seconds:15}") private val ttlSeconds: Long,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    suspend fun get(accountId: String): AccountOverview? = try {
        val raw = redisTemplate.opsForValue().get(key(accountId)).awaitSingleOrNull()
        if (raw == null) {
            metrics.recordCacheResult("miss")
            null
        } else {
            val overview = objectMapper.readValue(raw, AccountOverview::class.java)
            metrics.recordCacheResult("hit")
            overview
        }
    } catch (ex: Exception) {
        metrics.recordCacheResult("error")
        logger.warn("Redis read failed (fail-open) accountId={} reason={}", accountId, ex.javaClass.simpleName)
        null
    }

    suspend fun put(overview: AccountOverview) {
        if (overview.partial) return
        try {
            val payload = objectMapper.writeValueAsString(overview.copy(cacheStatus = "HIT"))
            redisTemplate.opsForValue()
                .set(key(overview.accountId), payload, Duration.ofSeconds(ttlSeconds))
                .awaitSingleOrNull()
        } catch (ex: Exception) {
            metrics.recordCacheResult("error")
            logger.warn("Redis write failed (fail-open) accountId={} reason={}", overview.accountId, ex.javaClass.simpleName)
        }
    }

    private fun key(accountId: String) = "finbridge:overview:$accountId"
}
