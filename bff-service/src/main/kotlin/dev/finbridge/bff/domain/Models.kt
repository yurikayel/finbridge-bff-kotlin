package dev.finbridge.bff.domain

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Positive
import jakarta.validation.constraints.Size
import java.util.UUID

data class CardSummaryView(
    val cardId: String,
    val brand: String,
    val last4: String,
    val status: String,
    val limitCents: Long,
    val usedCents: Long,
    val currency: String,
)

data class AccountOverview(
    val accountId: String,
    val holderName: String,
    val maskedDocument: String,
    val branchCode: String,
    val accountNumber: String,
    val balanceCents: Long,
    val currency: String,
    val status: String,
    val updatedAt: String,
    val cards: List<CardSummaryView>,
    val partial: Boolean,
    val degradedSections: List<String>,
    val cacheStatus: String = "MISS",
)

data class PixTransferRequest(
    @field:NotBlank
    @field:Size(max = 128)
    val idempotencyKey: String,
    @field:NotBlank
    @field:Size(max = 64)
    val sourceAccountId: String,
    @field:NotBlank
    @field:Size(max = 140)
    val destinationKey: String,
    @field:Positive
    val amountCents: Long,
    @field:Size(min = 3, max = 3)
    val currency: String = "BRL",
)

enum class PixTransferStatus {
    PENDING,
    PROCESSED,
    FAILED,
}

data class PixTransferResult(
    val id: UUID,
    val idempotencyKey: String,
    val sourceAccountId: String,
    val maskedDestination: String,
    val amountCents: Long,
    val currency: String,
    val status: PixTransferStatus,
    val correlationId: String,
    val duplicate: Boolean,
)

data class PixTransferPage(
    val items: List<PixTransferResult>,
    val limit: Int,
    val offset: Int,
    val totalCount: Long,
)

data class PixTransferEvent(
    val transferId: String,
    val idempotencyKey: String,
    val sourceAccountId: String,
    val maskedDestination: String,
    val amountCents: Long,
    val currency: String,
    val correlationId: String,
    val status: PixTransferStatus = PixTransferStatus.PENDING,
)

class AccountNotFoundException(accountId: String) : RuntimeException("Account not found: $accountId")
