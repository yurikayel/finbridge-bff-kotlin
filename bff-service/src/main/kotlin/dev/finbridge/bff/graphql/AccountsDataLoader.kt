package dev.finbridge.bff.graphql

import com.netflix.graphql.dgs.DgsDataLoader
import dev.finbridge.bff.client.CoreBankingGateway
import dev.finbridge.bff.domain.AccountNotFoundException
import dev.finbridge.bff.domain.AccountOverview
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.future.future
import org.dataloader.MappedBatchLoader
import java.util.concurrent.CompletionStage

/**
 * Aligns root accountOverview fetches at GraphQL execution level 1 so PerLevelDataLoaderDispatchStrategy
 * never flushes level-2 cards DataLoader keys before slower sibling aliases finish resolving.
 *
 * Uses supervisorScope so a failing key never cancels sibling coroutines in flight. Missing accounts
 * (AccountNotFoundException) map to null via omission from the result map. Unexpected failures and
 * CancellationException propagate rather than masking outages as missing accounts; see
 * docs/ADR-0001-dataloader-batching.md for the awaitAll/Try trade-off.
 */
@DgsDataLoader(name = "accounts")
class AccountsDataLoader(
    private val gateway: CoreBankingGateway,
) : MappedBatchLoader<String, AccountOverview> {

    private val loaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun load(keys: Set<String>): CompletionStage<Map<String, AccountOverview>> =
        loaderScope.future {
            supervisorScope {
                keys.map { id -> async { fetchAccountOrNull(id)?.let { id to it } } }
                    .awaitAll()
                    .filterNotNull()
                    .toMap()
            }
        }

    private suspend fun fetchAccountOrNull(accountId: String): AccountOverview? =
        try {
            val account = gateway.getAccount(accountId)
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
                cards = emptyList(),
                partial = false,
                degradedSections = emptyList(),
                cacheStatus = "BYPASS",
            )
        } catch (_: AccountNotFoundException) {
            null
        }
}
