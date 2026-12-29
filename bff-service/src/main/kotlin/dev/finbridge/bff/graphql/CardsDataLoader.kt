package dev.finbridge.bff.graphql

import com.netflix.graphql.dgs.DgsDataLoader
import dev.finbridge.bff.client.CoreBankingGateway
import dev.finbridge.bff.domain.CardSummaryView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.future.future
import org.dataloader.MappedBatchLoader
import java.util.concurrent.CompletionStage

/**
 * Batches card lookups across accounts into a single gRPC BatchGetCardSummaries call (N+1 elimination).
 */
@DgsDataLoader(name = "cards")
class CardsDataLoader(
    private val gateway: CoreBankingGateway,
) : MappedBatchLoader<String, List<CardSummaryView>> {

    private val loaderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun load(keys: Set<String>): CompletionStage<Map<String, List<CardSummaryView>>> =
        loaderScope.future {
            val batch = gateway.batchGetCards(keys.toList())
            keys.associateWith { batch[it].orEmpty() }
        }
}
