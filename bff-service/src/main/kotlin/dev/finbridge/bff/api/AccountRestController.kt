package dev.finbridge.bff.api

import dev.finbridge.bff.domain.AccountOverview
import dev.finbridge.bff.service.AccountOverviewService
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/accounts")
class AccountRestController(
    private val overviewService: AccountOverviewService,
) {
    @GetMapping("/{accountId}/overview")
    suspend fun getOverview(@PathVariable accountId: String): AccountOverview =
        overviewService.getOverview(accountId)
}
