package dev.finbridge.bff.pix

import dev.finbridge.bff.domain.PixTransferEvent
import dev.finbridge.bff.domain.PixTransferPage
import dev.finbridge.bff.domain.PixTransferRequest
import dev.finbridge.bff.domain.PixTransferResult
import dev.finbridge.bff.metrics.BffMetrics
import dev.finbridge.bff.util.LgpdMasker
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID

@Service
class PixTransferService(
    private val repository: PixTransferRepository,
    private val publisher: PixKafkaPublisher,
    private val metrics: BffMetrics,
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
        if (stored.duplicate) {
            metrics.recordPixTransfer("duplicate")
            return stored
        }
        publishNewTransfer(stored, correlationId)
        return stored
    }

    suspend fun listTransfers(accountId: String, limit: Int, offset: Int): PixTransferPage {
        val normalizedId = accountId.trim()
        require(ACCOUNT_ID_PATTERN.matches(normalizedId)) { "Invalid account id" }
        require(limit in MIN_LIMIT..MAX_LIMIT) { "limit must be between $MIN_LIMIT and $MAX_LIMIT" }
        require(offset >= 0) { "offset must be non-negative" }

        val items = repository.findBySourceAccountId(normalizedId, limit, offset)
            .map { it.copy(maskedDestination = LgpdMasker.maskPixKey(it.maskedDestination)) }
        val totalCount = repository.countBySourceAccountId(normalizedId)
        return PixTransferPage(
            items = items,
            limit = limit,
            offset = offset,
            totalCount = totalCount,
        )
    }

    private suspend fun publishNewTransfer(stored: PixTransferResult, correlationId: String) {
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
        metrics.recordPixTransfer("requested")
        logger.info(
            "Published pix.transfer.requested id={} dest={} correlationId={}",
            stored.id,
            stored.maskedDestination,
            correlationId,
        )
    }

    companion object {
        const val DEFAULT_LIMIT = 20
        const val MIN_LIMIT = 1
        const val MAX_LIMIT = 100
        private val ACCOUNT_ID_PATTERN = Regex("^[a-zA-Z0-9_-]{1,64}$")
    }
}
