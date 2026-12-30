package dev.finbridge.bff.graphql

import com.netflix.graphql.dgs.DgsComponent
import com.netflix.graphql.dgs.DgsData
import com.netflix.graphql.dgs.DgsDataFetchingEnvironment
import com.netflix.graphql.dgs.DgsQuery
import com.netflix.graphql.dgs.InputArgument
import dev.finbridge.bff.client.CoreBankingGateway
import dev.finbridge.bff.domain.AccountNotFoundException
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
    private val gateway: CoreBankingGateway,
    private val pixTransferService: PixTransferService,
) {

    @DgsQuery
    @PreAuthorize("hasAuthority('SCOPE_banking:read')")
    fun accountOverview(@InputArgument accountId: String): Mono<AccountOverview> = mono {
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
