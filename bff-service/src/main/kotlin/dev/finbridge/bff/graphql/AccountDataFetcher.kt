package dev.finbridge.bff.graphql

import com.netflix.graphql.dgs.DgsComponent
import com.netflix.graphql.dgs.DgsData
import com.netflix.graphql.dgs.DgsDataFetchingEnvironment
import com.netflix.graphql.dgs.DgsQuery
import com.netflix.graphql.dgs.InputArgument
import dev.finbridge.bff.domain.AccountOverview
import dev.finbridge.bff.domain.CardSummaryView
import dev.finbridge.bff.domain.PixTransferPage
import dev.finbridge.bff.pix.PixTransferService
import kotlinx.coroutines.reactor.mono
import org.springframework.security.access.prepost.PreAuthorize
import reactor.core.publisher.Mono
import java.util.concurrent.CompletableFuture

@DgsComponent
class AccountDataFetcher(
    private val pixTransferService: PixTransferService,
) {

    @DgsQuery
    @PreAuthorize("hasAuthority('SCOPE_banking:read')")
    fun accountOverview(
        @InputArgument accountId: String,
        dfe: DgsDataFetchingEnvironment,
    ): CompletableFuture<AccountOverview?> {
        val dataLoader = dfe.getDataLoader<String, AccountOverview?>("accounts")
            ?: return CompletableFuture.completedFuture(null)
        return dataLoader.load(accountId)
    }

    @DgsQuery
    @PreAuthorize("hasAuthority('SCOPE_banking:read')")
    fun pixTransfers(
        @InputArgument accountId: String,
        @InputArgument limit: Int? = null,
        @InputArgument offset: Int? = null,
    ): Mono<PixTransferPage> = mono {
        pixTransferService.listTransfers(
            accountId = accountId,
            limit = limit ?: PixTransferService.DEFAULT_LIMIT,
            offset = offset ?: 0,
        )
    }

    @DgsData(parentType = "AccountOverview", field = "cards")
    fun cards(dfe: DgsDataFetchingEnvironment): CompletableFuture<List<CardSummaryView>> {
        val overview = dfe.getSource<AccountOverview>()
            ?: return CompletableFuture.completedFuture(emptyList())
        val dataLoader = dfe.getDataLoader<String, List<CardSummaryView>>("cards")
            ?: return CompletableFuture.completedFuture(emptyList())
        return dataLoader.load(overview.accountId)
    }
}
