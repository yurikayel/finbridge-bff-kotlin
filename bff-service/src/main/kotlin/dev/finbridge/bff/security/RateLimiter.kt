package dev.finbridge.bff.security

import kotlin.math.ceil
import kotlin.math.floor

data class RateLimitDecision(
    val allowed: Boolean,
    val limit: Int,
    val remaining: Int,
    val retryAfterSeconds: Long,
)

/**
 * Pure-Kotlin, thread-safe, bounded token-bucket rate limiter.
 * Uses an access-ordered LinkedHashMap to prune stale entries and evict LRU keys.
 * Disabled whenever [rps] <= 0 (or non-finite) or [burst] <= 0.
 */
class RateLimiter(
    private val rps: Double = DEFAULT_RPS,
    private val burst: Int = DEFAULT_BURST,
    private val maxBuckets: Int = DEFAULT_MAX_BUCKETS,
    private val staleAfterNanos: Long = DEFAULT_STALE_AFTER_NANOS,
    private val clockNanos: () -> Long = System::nanoTime,
) {
    init {
        require(maxBuckets > 0) { "maxBuckets must be > 0" }
        require(staleAfterNanos >= 0L) { "staleAfterNanos must be >= 0" }
    }

    val enabled: Boolean = rps.isFinite() && rps > 0.0 && burst > 0

    private val lock = Any()
    private val buckets = LinkedHashMap<String, Bucket>(INITIAL_CAPACITY, LOAD_FACTOR, true)

    fun tryAcquire(key: String): RateLimitDecision {
        if (!enabled) return DISABLED_DECISION
        return synchronized(lock) {
            val nowNanos = clockNanos()
            val bucket = getOrCreateBucket(key, nowNanos)
            refill(bucket, nowNanos)
            if (bucket.tokens >= 1.0) {
                bucket.tokens -= 1.0
                val remaining = floor(bucket.tokens).toInt().coerceAtLeast(0)
                RateLimitDecision(allowed = true, limit = burst, remaining = remaining, retryAfterSeconds = 0L)
            } else {
                val deficit = 1.0 - bucket.tokens
                val retryAfter = ceil(deficit / rps).toLong().coerceAtLeast(1L)
                RateLimitDecision(allowed = false, limit = burst, remaining = 0, retryAfterSeconds = retryAfter)
            }
        }
    }

    internal fun trackedBucketCount(): Int = synchronized(lock) { buckets.size }

    private fun getOrCreateBucket(key: String, nowNanos: Long): Bucket {
        buckets[key]?.let { return it }
        if (buckets.size >= maxBuckets) {
            evictIfNeeded(nowNanos)
        }
        return Bucket(tokens = burst.toDouble(), lastRefillNanos = nowNanos).also {
            buckets[key] = it
        }
    }

    private fun refill(bucket: Bucket, nowNanos: Long) {
        val elapsedNanos = (nowNanos - bucket.lastRefillNanos).coerceAtLeast(0L)
        if (elapsedNanos == 0L) return
        val added = (elapsedNanos / NANOS_PER_SECOND) * rps
        bucket.tokens = (bucket.tokens + added).coerceAtMost(burst.toDouble())
        bucket.lastRefillNanos = nowNanos
    }

    private fun evictIfNeeded(nowNanos: Long) {
        val iterator = buckets.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (nowNanos - entry.value.lastRefillNanos < staleAfterNanos) break
            iterator.remove()
        }
        if (buckets.size >= maxBuckets) {
            val lru = buckets.entries.iterator()
            if (lru.hasNext()) {
                lru.next()
                lru.remove()
            }
        }
    }

    private class Bucket(
        var tokens: Double,
        var lastRefillNanos: Long,
    )

    companion object {
        const val DEFAULT_RPS = 100.0
        const val DEFAULT_BURST = 200
        const val DEFAULT_MAX_BUCKETS = 10_000
        const val DEFAULT_STALE_AFTER_NANOS = 60_000_000_000L
        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val INITIAL_CAPACITY = 16
        private const val LOAD_FACTOR = 0.75f
        private val DISABLED_DECISION = RateLimitDecision(
            allowed = true,
            limit = 0,
            remaining = 0,
            retryAfterSeconds = 0L,
        )
    }
}
