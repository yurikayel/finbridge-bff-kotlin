package dev.finbridge.bff.pix

import com.fasterxml.jackson.databind.ObjectMapper
import dev.finbridge.bff.domain.PixTransferEvent
import dev.finbridge.bff.domain.PixTransferStatus
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import org.springframework.kafka.annotation.KafkaListener
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class PixKafkaConsumer(
    private val repository: PixTransferRepository,
    private val objectMapper: ObjectMapper,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    @KafkaListener(
        topics = ["\${finbridge.kafka.pix-topic:pix.transfer.requested}"],
        groupId = "\${spring.kafka.consumer.group-id:finbridge-bff-pix}",
    )
    fun consume(payload: String) {
        val event = objectMapper.readValue(payload, PixTransferEvent::class.java)
        require(event.amountCents > 0) { "Invalid Pix transfer amount in event ${event.transferId}" }
        runBlocking {
            repository.updateStatus(UUID.fromString(event.transferId), PixTransferStatus.PROCESSED)
        }
        logger.info(
            "Pix transfer processed id={} account={} dest={} correlationId={}",
            event.transferId,
            event.sourceAccountId,
            event.maskedDestination,
            event.correlationId,
        )
    }
}
