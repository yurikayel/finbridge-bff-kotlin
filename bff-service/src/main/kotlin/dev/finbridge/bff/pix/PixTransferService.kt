package dev.finbridge.bff.pix

import dev.finbridge.bff.domain.PixTransferEvent
import dev.finbridge.bff.domain.PixTransferRequest
import dev.finbridge.bff.domain.PixTransferResult
import dev.finbridge.bff.util.LgpdMasker
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class PixTransferService(
    private val repository: PixTransferRepository,
    private val publisher: PixKafkaPublisher,
) {
    private val logger = LoggerFactory.getLogger(javaClass)

    suspend fun requestTransfer(request: PixTransferRequest, correlationId: String): PixTransferResult {
        val maskedDestination = LgpdMasker.maskPixKey(request.destinationKey)
        val stored = repository.insertIfAbsent(
            NewPixTransfer(
                id = UUID.randomUUID(),
                idempotencyKey = request.idempotencyKey,
                sourceAccountId = request.sourceAccountId,
                destinationKey = request.destinationKey,
                maskedDestination = maskedDestination,
                amountCents = request.amountCents,
                currency = request.currency,
                correlationId = correlationId,
            ),
        )
        if (!stored.duplicate) {
            publisher.publishRequested(
                PixTransferEvent(
                    transferId = stored.id.toString(),
                    idempotencyKey = stored.idempotencyKey,
                    sourceAccountId = stored.sourceAccountId,
                    maskedDestination = stored.maskedDestination,
                    amountCents = stored.amountCents,
                    currency = stored.currency,
                    correlationId = stored.correlationId,
                ),
            )
            logger.info(
                "Published pix.transfer.requested id={} dest={} correlationId={}",
                stored.id,
                stored.maskedDestination,
                correlationId,
            )
        }
        return stored
    }
}
