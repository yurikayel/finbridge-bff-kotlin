package dev.finbridge.bff.pix

import dev.finbridge.bff.domain.PixTransferResult
import dev.finbridge.bff.domain.PixTransferStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowMapper
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.util.UUID

data class NewPixTransfer(
    val id: UUID,
    val idempotencyKey: String,
    val sourceAccountId: String,
    val destinationKey: String,
    val maskedDestination: String,
    val amountCents: Long,
    val currency: String,
    val correlationId: String,
)

@Repository
class PixTransferRepository(
    private val jdbcTemplate: JdbcTemplate,
) {
    private val rowMapper = RowMapper { rs: ResultSet, _: Int ->
        PixTransferResult(
            id = UUID.fromString(rs.getString("id")),
            idempotencyKey = rs.getString("idempotency_key"),
            sourceAccountId = rs.getString("source_account_id"),
            maskedDestination = rs.getString("masked_destination"),
            amountCents = rs.getLong("amount_cents"),
            currency = rs.getString("currency").trim(),
            status = PixTransferStatus.valueOf(rs.getString("status")),
            correlationId = rs.getString("correlation_id"),
            duplicate = false,
        )
    }

    /**
     * Inserts a transfer idempotently. Returns the stored row and whether it already existed.
     */
    suspend fun insertIfAbsent(transfer: NewPixTransfer): PixTransferResult = withContext(Dispatchers.IO) {
        val inserted = jdbcTemplate.update(
            """
            INSERT INTO pix_transfers (
                id, idempotency_key, source_account_id, destination_key,
                masked_destination, amount_cents, currency, status, correlation_id
            ) VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?)
            ON CONFLICT (idempotency_key) DO NOTHING
            """.trimIndent(),
            transfer.id,
            transfer.idempotencyKey,
            transfer.sourceAccountId,
            transfer.destinationKey,
            transfer.maskedDestination,
            transfer.amountCents,
            transfer.currency.uppercase(),
            transfer.correlationId,
        )
        val stored = findByIdempotencyKeyBlocking(transfer.idempotencyKey)
            ?: error("Pix transfer missing after idempotent insert: ${transfer.idempotencyKey}")
        stored.copy(duplicate = inserted == 0)
    }

    suspend fun findByIdempotencyKey(idempotencyKey: String): PixTransferResult? = withContext(Dispatchers.IO) {
        findByIdempotencyKeyBlocking(idempotencyKey)
    }

    suspend fun updateStatus(id: UUID, status: PixTransferStatus): Int = withContext(Dispatchers.IO) {
        jdbcTemplate.update(
            "UPDATE pix_transfers SET status = ?, updated_at = NOW() WHERE id = ?",
            status.name,
            id,
        )
    }

    suspend fun findBySourceAccountId(
        sourceAccountId: String,
        limit: Int,
        offset: Int,
    ): List<PixTransferResult> = withContext(Dispatchers.IO) {
        jdbcTemplate.query(
            """
            SELECT id, idempotency_key, source_account_id, masked_destination,
                   amount_cents, currency, status, correlation_id
            FROM pix_transfers
            WHERE source_account_id = ?
            ORDER BY created_at DESC, id DESC
            LIMIT ? OFFSET ?
            """.trimIndent(),
            rowMapper,
            sourceAccountId,
            limit,
            offset,
        )
    }

    suspend fun countBySourceAccountId(sourceAccountId: String): Long = withContext(Dispatchers.IO) {
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM pix_transfers WHERE source_account_id = ?",
            Long::class.java,
            sourceAccountId,
        ) ?: 0L
    }

    private fun findByIdempotencyKeyBlocking(idempotencyKey: String): PixTransferResult? =
        jdbcTemplate.query(
            """
            SELECT id, idempotency_key, source_account_id, masked_destination,
                   amount_cents, currency, status, correlation_id
            FROM pix_transfers WHERE idempotency_key = ?
            """.trimIndent(),
            rowMapper,
            idempotencyKey,
        ).firstOrNull()
}
