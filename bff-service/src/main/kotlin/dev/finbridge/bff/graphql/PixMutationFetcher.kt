package dev.finbridge.bff.graphql

import com.netflix.graphql.dgs.DgsComponent
import com.netflix.graphql.dgs.DgsMutation
import com.netflix.graphql.dgs.InputArgument
import dev.finbridge.bff.domain.PixTransferRequest
import dev.finbridge.bff.domain.PixTransferResult
import dev.finbridge.bff.pix.PixTransferService
import kotlinx.coroutines.reactor.mono
import org.springframework.security.access.prepost.PreAuthorize
import reactor.core.publisher.Mono
import java.util.UUID

data class PixTransferGraphQlInput(
    val idempotencyKey: String,
    val sourceAccountId: String,
    val destinationKey: String,
    val amountCents: Int,
    val currency: String = "BRL",
)

@DgsComponent
class PixMutationFetcher(
    private val pixTransferService: PixTransferService,
) {

    @DgsMutation
    @PreAuthorize("hasAuthority('SCOPE_pix:write')")
    fun requestPixTransfer(@InputArgument input: PixTransferGraphQlInput): Mono<PixTransferResult> = mono {
        val request = PixTransferRequest(
            idempotencyKey = input.idempotencyKey,
            sourceAccountId = input.sourceAccountId,
            destinationKey = input.destinationKey,
            amountCents = input.amountCents.toLong(),
            currency = input.currency,
        )
        pixTransferService.requestTransfer(request, UUID.randomUUID().toString())
    }
}
