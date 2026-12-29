package dev.finbridge.core

import dev.finbridge.banking.v1.AccountResponse
import dev.finbridge.banking.v1.CardInfo
import dev.finbridge.banking.v1.accountResponse
import dev.finbridge.banking.v1.cardInfo

/**
 * Strictly fictional banking accounts and cards for local/CI demonstration.
 */
object CoreBankingData {
    val accounts: Map<String, AccountResponse> = mapOf(
        "acc-001" to accountResponse {
            accountId = "acc-001"
            holderName = "Marina Oliveira"
            maskedDocument = "***.456.789-**"
            branchCode = "0001"
            accountNumber = "102938-4"
            balanceCents = 1_245_890L
            currency = "BRL"
            status = "ACTIVE"
            updatedAt = "2026-01-15T10:30:00Z"
        },
        "acc-002" to accountResponse {
            accountId = "acc-002"
            holderName = "Rafael Mendes"
            maskedDocument = "***.987.654-**"
            branchCode = "0001"
            accountNumber = "554433-2"
            balanceCents = 489_050L
            currency = "BRL"
            status = "ACTIVE"
            updatedAt = "2026-01-15T10:31:00Z"
        },
    )

    val cardsByAccount: Map<String, List<CardInfo>> = mapOf(
        "acc-001" to listOf(
            cardInfo {
                cardId = "card-001"
                brand = "VISA"
                last4 = "4242"
                status = "ACTIVE"
                limitCents = 1_500_000L
                usedCents = 312_400L
                currency = "BRL"
            },
            cardInfo {
                cardId = "card-002"
                brand = "MASTERCARD"
                last4 = "8819"
                status = "ACTIVE"
                limitCents = 500_000L
                usedCents = 45_900L
                currency = "BRL"
            },
        ),
        "acc-002" to listOf(
            cardInfo {
                cardId = "card-003"
                brand = "ELO"
                last4 = "1107"
                status = "ACTIVE"
                limitCents = 800_000L
                usedCents = 190_000L
                currency = "BRL"
            },
        ),
    )
}
