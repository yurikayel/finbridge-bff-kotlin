package dev.finbridge.bff.api

import dev.finbridge.bff.domain.AccountOverview
import dev.finbridge.bff.domain.PixTransferPage
import dev.finbridge.bff.pix.PixTransferService
import dev.finbridge.bff.service.AccountOverviewService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/accounts")
class AccountRestController(
    private val overviewService: AccountOverviewService,
    private val pixTransferService: PixTransferService,
) {
    @GetMapping("/{accountId}/overview")
    suspend fun getOverview(@PathVariable accountId: String): AccountOverview =
        overviewService.getOverview(accountId)

    @GetMapping("/{id}/pix/transfers")
    suspend fun listPixTransfers(
        @PathVariable id: String,
        @RequestParam(defaultValue = "${PixTransferService.DEFAULT_LIMIT}") limit: Int,
        @RequestParam(defaultValue = "0") offset: Int,
    ): PixTransferPage = pixTransferService.listTransfers(id, limit, offset)
}
