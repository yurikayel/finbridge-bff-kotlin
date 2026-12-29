package dev.finbridge.bff.config

import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.common.TopicPartition
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.kafka.config.TopicBuilder
import org.springframework.kafka.core.KafkaOperations
import org.springframework.kafka.listener.CommonErrorHandler
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer
import org.springframework.kafka.listener.DefaultErrorHandler
import org.springframework.util.backoff.FixedBackOff

@Configuration
class KafkaConfig(
    @Value("\${finbridge.kafka.pix-topic:pix.transfer.requested}") private val pixTopic: String,
    @Value("\${finbridge.kafka.pix-dlt-topic:pix.transfer.requested.DLT}") private val pixDltTopic: String,
) {

    @Bean
    fun pixTransferTopic(): NewTopic = TopicBuilder.name(pixTopic).partitions(3).replicas(1).build()

    @Bean
    fun pixTransferDltTopic(): NewTopic = TopicBuilder.name(pixDltTopic).partitions(3).replicas(1).build()

    @Bean
    fun kafkaErrorHandler(kafkaOperations: KafkaOperations<String, String>): CommonErrorHandler {
        val recoverer = DeadLetterPublishingRecoverer(kafkaOperations) { record, _ ->
            TopicPartition(pixDltTopic, record.partition())
        }
        return DefaultErrorHandler(recoverer, FixedBackOff(200L, 2L))
    }
}
