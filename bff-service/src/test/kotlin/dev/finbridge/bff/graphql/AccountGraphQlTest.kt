package dev.finbridge.bff.graphql

import com.netflix.graphql.dgs.DgsQueryExecutor
import dev.finbridge.banking.v1.accountResponse
import dev.finbridge.bff.client.CoreBankingGateway
import dev.finbridge.bff.domain.CardSummaryView
import dev.finbridge.bff.pix.PixTransferService
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.test.context.TestPropertySource

@SpringBootTest(
    classes = [
        AccountDataFetcher::class,
        CardsDataLoader::class,
        PixMutationFetcher::class,
        AccountGraphQlTest.TestConfig::class,
        com.netflix.graphql.dgs.springgraphql.autoconfig.DgsSpringGraphQLAutoConfiguration::class,
        org.springframework.boot.autoconfigure.graphql.GraphQlAutoConfiguration::class,
    ],
)
@TestPropertySource(
    properties = [
        "spring.graphql.schema.locations=classpath:schema/",
        "finbridge.security.jwt-hs256-secret=finbridge-graphql-test-signing-key-32bytes-min",
    ],
)
class AccountGraphQlTest {

    @Autowired
    private lateinit var dgsQueryExecutor: DgsQueryExecutor

    @Autowired
    private lateinit var gateway: CoreBankingGateway

    @Autowired
    private lateinit var cardsDataLoader: CardsDataLoader

    @TestConfiguration
    class TestConfig {
        @Bean
        fun coreBankingGateway(): CoreBankingGateway = mockk()

        @Bean
        fun pixTransferService(): PixTransferService = mockk()

        @Bean
        fun reactiveAdapterRegistry(): org.springframework.core.ReactiveAdapterRegistry =
            org.springframework.core.ReactiveAdapterRegistry.getSharedInstance()
    }

    @Test
    @WithMockUser(authorities = ["SCOPE_banking:read"])
    fun `executes accountOverview query and batches cards through DataLoader`() {
        coEvery { gateway.getAccount("acc-001") } returns accountResponse {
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
        coEvery { gateway.batchGetCards(listOf("acc-001")) } returns mapOf(
            "acc-001" to listOf(
                CardSummaryView("card-001", "VISA", "4242", "ACTIVE", 1_500_000L, 312_400L, "BRL"),
            ),
        )

        val query = """
            query {
              accountOverview(accountId: "acc-001") {
                accountId
                holderName
                balanceCents
                cards {
                  cardId
                  brand
                  last4
                }
              }
            }
        """.trimIndent()

        val doc = dgsQueryExecutor.executeAndGetDocumentContext(query)

        assertEquals("acc-001", doc.read<String>("data.accountOverview.accountId"))
        assertEquals("4242", doc.read<String>("data.accountOverview.cards[0].last4"))
        coVerify(exactly = 1) { gateway.batchGetCards(listOf("acc-001")) }
    }

    @Test
    fun `CardsDataLoader coalesces multiple account ids into a single batch gRPC call`() {
        io.mockk.clearMocks(gateway)
        coEvery { gateway.batchGetCards(listOf("acc-001", "acc-002")) } returns mapOf(
            "acc-001" to listOf(CardSummaryView("card-001", "VISA", "4242", "ACTIVE", 1_500_000L, 312_400L, "BRL")),
            "acc-002" to listOf(CardSummaryView("card-003", "ELO", "1107", "ACTIVE", 800_000L, 190_000L, "BRL")),
        )

        val result = cardsDataLoader.load(linkedSetOf("acc-001", "acc-002")).toCompletableFuture().join()

        assertEquals("4242", result["acc-001"]?.single()?.last4)
        assertEquals("1107", result["acc-002"]?.single()?.last4)
        coVerify(exactly = 1) { gateway.batchGetCards(listOf("acc-001", "acc-002")) }
    }
}
