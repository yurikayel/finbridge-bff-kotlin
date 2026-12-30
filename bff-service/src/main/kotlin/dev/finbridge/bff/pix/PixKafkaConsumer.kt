package dev.finbridge.bff.pix

import com.fasterxml.jackson.databind.ObjectMapper
import dev.finbridge.bff.domain.PixTransferEvent
import dev.finbridge.bff.domain.PixTransferStatus
import dev.finbridge.bff.metrics.BffMetrics
import dev.finbridge.bff.util.LgpdMasker
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class PixKafkaConsumer(
    private val repository: PixTransferRepository,
    private val objectMapper: ObjectMapper,
    private val eventHub: PixEventHub,
    private val metrics: BffMetrics,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @KafkaListener(
        topics = ["\${finbridge.kafka.pix-topic:pix.transfer.requested}"],
        groupId = "\${spring.kafka.consumer.group-id:finbridge-bff-pix}",
    )
    fun consume(payload: String) {
        val event = objectMapper.readValue(payload, PixTransferEvent::class.java)
        if (event.amountCents <= 0) {
            emitStatus(event, PixTransferStatus.FAILED)
            throw IllegalArgumentException("Invalid Pix transfer amount in event ${event.transferId}")
        }
        processEvent(event)
    }

    private fun processEvent(event: PixTransferEvent) {
        try {
            runBlocking {
                repository.updateStatus(UUID.fromString(event.transferId), PixTransferStatus.PROCESSED)
            }
            emitStatus(event, PixTransferStatus.PROCESSED)
        } catch (ex: Exception) {
            emitStatus(event, PixTransferStatus.FAILED)
            throw ex
        }
    }

    private fun emitStatus(event: PixTransferEvent, status: PixTransferStatus) {
        val updated = event.copy(status = status)
        metrics.recordPixTransfer(status.name.lowercase())
        eventHub.publish(updated)
        logger.info(
            "Pix transfer {} id={} account={} dest={} correlationId={}",
            status.name.lowercase(),
            updated.transferId,
            updated.sourceAccountId,
            LgpdMasker.maskPixKey(updated.maskedDestination),
            updated.correlationId,
        )
    }
}
