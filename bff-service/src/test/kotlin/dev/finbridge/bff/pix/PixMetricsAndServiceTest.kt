package dev.finbridge.bff.pix

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import dev.finbridge.bff.cache.OverviewCache
import dev.finbridge.bff.domain.AccountOverview
import dev.finbridge.bff.domain.PixTransferRequest
import dev.finbridge.bff.domain.PixTransferResult
import dev.finbridge.bff.domain.PixTransferStatus
import dev.finbridge.bff.metrics.BffMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.data.redis.core.ReactiveStringRedisTemplate
import org.springframework.data.redis.core.ReactiveValueOperations
import reactor.core.publisher.Mono
import java.util.UUID

class PixMetricsAndServiceTest {

    @Test
    fun `records requested and duplicate pix transfer counters`(): Unit = runTest {
        val registry = SimpleMeterRegistry()
        val metrics = BffMetrics(registry)
        val repository = mockk<PixTransferRepository>()
        val publisher = mockk<PixKafkaPublisher>(relaxed = true)
        val service = PixTransferService(repository, publisher, metrics)
        val request = PixTransferRequest("idem-m1", "acc-001", "marina@example.com", 10_000L)
        val base = PixTransferResult(
            id = UUID.randomUUID(),
            idempotencyKey = "idem-m1",
            sourceAccountId = "acc-001",
            maskedDestination = "ma***@example.com",
            amountCents = 10_000L,
            currency = "BRL",
            status = PixTransferStatus.PENDING,
            correlationId = "corr-1",
            duplicate = false,
        )
        coEvery { repository.insertIfAbsent(any()) } returnsMany listOf(base, base.copy(duplicate = true))

        service.requestTransfer(request, "corr-1")
        service.requestTransfer(request, "corr-2")

        assertEquals(1.0, registry.counter(BffMetrics.PIX_TRANSFERS_METRIC, "outcome", "requested").count())
        assertEquals(1.0, registry.counter(BffMetrics.PIX_TRANSFERS_METRIC, "outcome", "duplicate").count())
    }

    @Test
    fun `records cache hit miss and error counters`(): Unit = runTest {
        val registry = SimpleMeterRegistry()
        val objectMapper = jacksonObjectMapper()
        val valueOps = mockk<ReactiveValueOperations<String, String>>()
        val redis = mockk<ReactiveStringRedisTemplate>()
        every { redis.opsForValue() } returns valueOps
        val overview = AccountOverview(
            "acc-001", "Marina", "***.456.789-**", "0001", "102938-4",
            1000L, "BRL", "ACTIVE", "2026-01-15T10:30:00Z", emptyList(), false, emptyList(),
        )
        every { valueOps.get("finbridge:overview:acc-001") } returnsMany listOf(
            Mono.empty(),
            Mono.just(objectMapper.writeValueAsString(overview)),
            Mono.error(RuntimeException("redis down")),
        )
        val cache = OverviewCache(redis, objectMapper, BffMetrics(registry), 15L)

        assertNull(cache.get("acc-001"))
        assertEquals("acc-001", cache.get("acc-001")?.accountId)
        assertNull(cache.get("acc-001"))
        assertEquals(1.0, registry.counter(BffMetrics.CACHE_METRIC, "result", "miss").count())
        assertEquals(1.0, registry.counter(BffMetrics.CACHE_METRIC, "result", "hit").count())
        assertEquals(1.0, registry.counter(BffMetrics.CACHE_METRIC, "result", "error").count())
    }

    @Test
    fun `listTransfers validates bounds and masks destinations`(): Unit = runTest {
        val repository = mockk<PixTransferRepository>()
        val service = PixTransferService(repository, mockk(relaxed = true), BffMetrics(SimpleMeterRegistry()))

        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { service.listTransfers("acc-001", 0, 0) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { service.listTransfers("acc-001", 101, 0) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { service.listTransfers("acc-001", 20, -1) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            kotlinx.coroutines.runBlocking { service.listTransfers("bad id", 20, 0) }
        }

        coEvery { repository.findBySourceAccountId("acc-001", 20, 0) } returns listOf(
            PixTransferResult(
                UUID.randomUUID(), "idem-1", "acc-001", "12345678901",
                500L, "BRL", PixTransferStatus.PROCESSED, "corr-1", false,
            ),
        )
        coEvery { repository.countBySourceAccountId("acc-001") } returns 1L

        val page = service.listTransfers("acc-001", 20, 0)
        assertEquals("***.456.789-**", page.items.single().maskedDestination)
        assertEquals(1L, page.totalCount)
    }
}
