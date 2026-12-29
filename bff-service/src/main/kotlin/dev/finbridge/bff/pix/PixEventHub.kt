package dev.finbridge.bff.pix

import dev.finbridge.bff.domain.PixTransferEvent
import dev.finbridge.bff.util.LgpdMasker
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filter
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/**
 * In-memory reactive broadcast hub for Pix transfer lifecycle events.
 * Uses a bounded buffer with DROP_OLDEST so slow SSE clients never block Kafka consumers.
 */
@Component
class PixEventHub {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val stream = MutableSharedFlow<PixTransferEvent>(
        replay = 0,
        extraBufferCapacity = DEFAULT_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    fun publish(event: PixTransferEvent): Boolean {
        val masked = maskEvent(event)
        val emitted = stream.tryEmit(masked)
        if (!emitted) {
            logger.warn(
                "Dropped Pix SSE event transferId={} account={} correlationId={}",
                masked.transferId,
                masked.sourceAccountId,
                masked.correlationId,
            )
        }
        return emitted
    }

    fun subscribe(accountId: String): Flow<PixTransferEvent> =
        stream.filter { it.sourceAccountId == accountId }

    private fun maskEvent(event: PixTransferEvent): PixTransferEvent =
        event.copy(maskedDestination = LgpdMasker.maskPixKey(event.maskedDestination))

    companion object {
        const val DEFAULT_BUFFER_CAPACITY = 64
    }
}
