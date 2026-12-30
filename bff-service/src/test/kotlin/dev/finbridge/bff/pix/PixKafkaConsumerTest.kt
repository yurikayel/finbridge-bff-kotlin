package dev.finbridge.bff.pix

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import dev.finbridge.bff.domain.PixTransferEvent
import dev.finbridge.bff.domain.PixTransferStatus
import dev.finbridge.bff.metrics.BffMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.UUID

class PixKafkaConsumerTest {

    private val objectMapper = jacksonObjectMapper()

    @Test
    fun `publishes PROCESSED masked event to hub when Kafka payload is valid`(): Unit = runTest {
        val transferId = UUID.randomUUID()
        val repository = mockk<PixTransferRepository>()
        coEvery { repository.updateStatus(transferId, PixTransferStatus.PROCESSED) } returns 1
        val eventHub = PixEventHub()
        val registry = SimpleMeterRegistry()
        val consumer = PixKafkaConsumer(repository, objectMapper, eventHub, BffMetrics(registry))
        val payload = objectMapper.writeValueAsString(
            PixTransferEvent(
                transferId = transferId.toString(),
                idempotencyKey = "idem-ok",
                sourceAccountId = "acc-001",
                maskedDestination = "12345678901",
                amountCents = 5_000L,
                currency = "BRL",
                correlationId = "corr-ok",
            ),
        )

        val received = async { withTimeout(2_000L) { eventHub.subscribe("acc-001").first() } }
        testScheduler.runCurrent()
        consumer.consume(payload)

        val event = received.await()
        assertEquals(PixTransferStatus.PROCESSED, event.status)
        assertEquals("***.456.789-**", event.maskedDestination)
        assertEquals(1.0, registry.counter(BffMetrics.PIX_TRANSFERS_METRIC, "outcome", "processed").count())
    }

    @Test
    fun `publishes FAILED event and throws on non-positive amount`(): Unit = runTest {
        val repository = mockk<PixTransferRepository>()
        val eventHub = PixEventHub()
        val registry = SimpleMeterRegistry()
        val consumer = PixKafkaConsumer(repository, objectMapper, eventHub, BffMetrics(registry))
        val payload = objectMapper.writeValueAsString(
            PixTransferEvent(
                transferId = UUID.randomUUID().toString(),
                idempotencyKey = "idem-bad",
                sourceAccountId = "acc-002",
                maskedDestination = "bad@example.com",
                amountCents = 0L,
                currency = "BRL",
                correlationId = "corr-bad",
            ),
        )

        val received = async { withTimeout(2_000L) { eventHub.subscribe("acc-002").first() } }
        testScheduler.runCurrent()
        assertThrows(IllegalArgumentException::class.java) { consumer.consume(payload) }

        val event = received.await()
        assertEquals(PixTransferStatus.FAILED, event.status)
        assertEquals("ba***@example.com", event.maskedDestination)
        assertEquals(1.0, registry.counter(BffMetrics.PIX_TRANSFERS_METRIC, "outcome", "failed").count())
    }
}
