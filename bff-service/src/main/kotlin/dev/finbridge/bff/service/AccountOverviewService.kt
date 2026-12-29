package dev.finbridge.bff.service

import dev.finbridge.bff.cache.OverviewCache
import dev.finbridge.bff.client.CoreBankingGateway
import dev.finbridge.bff.domain.AccountOverview
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.springframework.stereotype.Service

@Service
class AccountOverviewService(
    private val gateway: CoreBankingGateway,
    private val cache: OverviewCache,
) {

    suspend fun getOverview(accountId: String): AccountOverview {
        cache.get(accountId)?.let { return it.copy(cacheStatus = "HIT") }

        val overview = coroutineScope {
            val accountDeferred = async { gateway.getAccount(accountId) }
            val cardsDeferred = async { gateway.getCardsResilient(accountId) }

            val account = accountDeferred.await()
            val cardsResult = cardsDeferred.await()
            val degraded = if (cardsResult.degraded) listOf("cards") else emptyList()

            AccountOverview(
                accountId = account.accountId,
                holderName = account.holderName,
                maskedDocument = account.maskedDocument,
                branchCode = account.branchCode,
                accountNumber = account.accountNumber,
                balanceCents = account.balanceCents,
                currency = account.currency,
                status = account.status,
                updatedAt = account.updatedAt,
                cards = cardsResult.cards,
                partial = cardsResult.degraded,
                degradedSections = degraded,
                cacheStatus = "MISS",
            )
        }

        cache.put(overview)
        return overview
    }
}
