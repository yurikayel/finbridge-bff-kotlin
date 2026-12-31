package dev.finbridge.bff.pix

import com.fasterxml.jackson.databind.ObjectMapper
import dev.finbridge.bff.domain.PixTransferEvent
import dev.finbridge.bff.metrics.BffMetrics
import dev.finbridge.bff.util.LgpdMasker
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component

@Component
class PixDltConsumer(
    private val objectMapper: ObjectMapper,
    private val metrics: BffMetrics,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @KafkaListener(
        topics = ["\${finbridge.kafka.pix-dlt-topic:pix.transfer.requested.DLT}"],
        groupId = "\${finbridge.kafka.dlt-group-id:finbridge-bff-pix-dlt}",
    )
    fun consume(payload: String) {
        val event = parseEventOrNull(payload)
        if (event == null) {
            metrics.recordPixDlt("malformed_payload")
            logger.error("Pix DLT received malformed payload length={}", payload.length)
            return
        }
        metrics.recordPixDlt("processing_error")
        logger.error(
            "Pix DLT event id={} account={} dest={} correlationId={}",
            event.transferId,
            event.sourceAccountId,
            LgpdMasker.maskPixKey(event.maskedDestination),
            event.correlationId,
        )
    }

    private fun parseEventOrNull(payload: String): PixTransferEvent? =
        try {
            objectMapper.readValue(payload, PixTransferEvent::class.java)
        } catch (_: Exception) {
            null
        }
}
