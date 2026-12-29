package dev.finbridge.bff.service

import dev.finbridge.banking.v1.accountResponse
import dev.finbridge.bff.cache.OverviewCache
import dev.finbridge.bff.client.CardsFetchResult
import dev.finbridge.bff.client.CoreBankingGateway
import dev.finbridge.bff.domain.AccountOverview
import dev.finbridge.bff.domain.CardSummaryView
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AccountOverviewServiceTest {

    private val gateway = mockk<CoreBankingGateway>()
    private val cache = mockk<OverviewCache>(relaxed = true)
    private val service = AccountOverviewService(gateway, cache)

    private val sampleAccount = accountResponse {
        accountId = "acc-001"
        holderName = "Marina Oliveira"
        maskedDocument = "***.456.789-**"
        branchCode = "0001"
        accountNumber = "102938-4"
        balanceCents = 1_245_890L
        currency = "BRL"
        status = "ACTIVE"
        updatedAt = "2026-01-15T10:30:00Z"
    }

    private val sampleCard = CardSummaryView(
        cardId = "card-001",
        brand = "VISA",
        last4 = "4242",
        status = "ACTIVE",
        limitCents = 1_500_000L,
        usedCents = 312_400L,
        currency = "BRL",
    )

    @Test
    fun `returns cached overview as HIT without calling gRPC`() = runTest {
        val cached = AccountOverview(
            accountId = "acc-001",
            holderName = "Marina Oliveira",
            maskedDocument = "***.456.789-**",
            branchCode = "0001",
            accountNumber = "102938-4",
            balanceCents = 1_245_890L,
            currency = "BRL",
            status = "ACTIVE",
            updatedAt = "2026-01-15T10:30:00Z",
            cards = listOf(sampleCard),
            partial = false,
            degradedSections = emptyList(),
        )
        coEvery { cache.get("acc-001") } returns cached

        val result = service.getOverview("acc-001")

        assertEquals("HIT", result.cacheStatus)
        assertFalse(result.partial)
        coVerify(exactly = 0) { gateway.getAccount(any()) }
    }

    @Test
    fun `aggregates account and cards on MISS and populates cache`() = runTest {
        coEvery { cache.get("acc-001") } returns null
        coEvery { gateway.getAccount("acc-001") } returns sampleAccount
        coEvery { gateway.getCardsResilient("acc-001") } returns CardsFetchResult(listOf(sampleCard), degraded = false)

        val result = service.getOverview("acc-001")

        assertEquals("MISS", result.cacheStatus)
        assertFalse(result.partial)
        assertEquals(emptyList<String>(), result.degradedSections)
        assertEquals(1, result.cards.size)
        coVerify(exactly = 1) { cache.put(match { !it.partial && it.accountId == "acc-001" }) }
    }

    @Test
    fun `returns partial overview with degradedSections when card service degrades`() = runTest {
        coEvery { cache.get("acc-001") } returns null
        coEvery { gateway.getAccount("acc-001") } returns sampleAccount
        coEvery { gateway.getCardsResilient("acc-001") } returns CardsFetchResult(emptyList(), degraded = true)

        val result = service.getOverview("acc-001")

        assertTrue(result.partial)
        assertEquals(listOf("cards"), result.degradedSections)
        assertTrue(result.cards.isEmpty())
    }
}
