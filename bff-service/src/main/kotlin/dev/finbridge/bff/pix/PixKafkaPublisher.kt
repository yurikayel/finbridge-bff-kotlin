package dev.finbridge.bff.pix

import com.fasterxml.jackson.databind.ObjectMapper
import dev.finbridge.bff.domain.PixTransferEvent
import kotlinx.coroutines.future.await
import org.springframework.beans.factory.annotation.Value
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.stereotype.Component

@Component
class PixKafkaPublisher(
    private val kafkaTemplate: KafkaTemplate<String, String>,
    private val objectMapper: ObjectMapper,
    @Value("\${finbridge.kafka.pix-topic:pix.transfer.requested}") private val pixTopic: String,
) {
    suspend fun publishRequested(event: PixTransferEvent) {
        val payload = objectMapper.writeValueAsString(event)
        kafkaTemplate.send(pixTopic, event.idempotencyKey, payload).await()
    }
}
