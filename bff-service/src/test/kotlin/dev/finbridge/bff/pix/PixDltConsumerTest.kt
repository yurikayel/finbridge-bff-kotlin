package dev.finbridge.bff.pix

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import dev.finbridge.bff.domain.PixTransferEvent
import dev.finbridge.bff.metrics.BffMetrics
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import java.util.UUID

class PixDltConsumerTest {

    private val objectMapper = jacksonObjectMapper()

    @Test
    fun `records metric and logs LGPD masked key for valid DLT event`(): Unit {
        val registry = SimpleMeterRegistry()
        val consumer = PixDltConsumer(objectMapper, BffMetrics(registry))
        val appender = attachListAppender()
        val rawCpf = "12345678901"
        val payload = objectMapper.writeValueAsString(
            PixTransferEvent(
                transferId = UUID.randomUUID().toString(),
                idempotencyKey = "idem-dlt-1",
                sourceAccountId = "acc-001",
                maskedDestination = rawCpf,
                amountCents = 0L,
                currency = "BRL",
                correlationId = "corr-dlt-1",
            ),
        )

        try {
            assertDoesNotThrow { consumer.consume(payload) }
            val messages = appender.list.joinToString("\n") { it.formattedMessage }
            assertEquals(1.0, registry.counter(BffMetrics.PIX_DLT_METRIC, "reason", "processing_error").count())
            assertTrue(messages.contains("***.456.789-**"))
            assertFalse(messages.contains(rawCpf))
        } finally {
            detachListAppender(appender)
        }
    }

    @Test
    fun `records metric without throwing or leaking raw payload for malformed DLT event`(): Unit {
        val registry = SimpleMeterRegistry()
        val consumer = PixDltConsumer(objectMapper, BffMetrics(registry))
        val appender = attachListAppender()
        val poisonPayload = """{"destinationKey":"secret@example.com", broken"""

        try {
            assertDoesNotThrow { consumer.consume(poisonPayload) }
            val messages = appender.list.joinToString("\n") { it.formattedMessage }
            assertEquals(1.0, registry.counter(BffMetrics.PIX_DLT_METRIC, "reason", "malformed_payload").count())
            assertFalse(messages.contains("secret@example.com"))
            assertTrue(messages.contains("length=${poisonPayload.length}"))
        } finally {
            detachListAppender(appender)
        }
    }

    private fun attachListAppender(): ListAppender<ILoggingEvent> {
        val logger = LoggerFactory.getLogger(PixDltConsumer::class.java) as Logger
        return ListAppender<ILoggingEvent>().apply {
            start()
            logger.addAppender(this)
        }
    }

    private fun detachListAppender(appender: ListAppender<ILoggingEvent>): Unit {
        val logger = LoggerFactory.getLogger(PixDltConsumer::class.java) as Logger
        logger.detachAppender(appender)
        appender.stop()
    }
}
