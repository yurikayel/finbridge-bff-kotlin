package dev.finbridge.bff.graphql

import com.netflix.graphql.dgs.DgsQueryExecutor
import dev.finbridge.banking.v1.accountResponse
import dev.finbridge.bff.client.CoreBankingGateway
import dev.finbridge.bff.config.GraphQlSecurityConfig
import dev.finbridge.bff.domain.AccountNotFoundException
import dev.finbridge.bff.domain.CardSummaryView
import dev.finbridge.bff.domain.PixTransferPage
import dev.finbridge.bff.domain.PixTransferResult
import dev.finbridge.bff.domain.PixTransferStatus
import dev.finbridge.bff.pix.PixTransferService
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.security.test.context.support.WithMockUser
import org.springframework.test.context.TestPropertySource

@SpringBootTest(
    classes = [
        AccountDataFetcher::class,
        AccountsDataLoader::class,
        CardsDataLoader::class,
        PixMutationFetcher::class,
        GraphQlSecurityConfig::class,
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

    @Autowired
    private lateinit var pixTransferService: PixTransferService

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
        clearMocks(gateway)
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

    @Test
    @WithMockUser(authorities = ["SCOPE_banking:read"])
    fun `executes pixTransfers query returning masked items and pagination metadata`(): Unit {
        val txId = UUID.randomUUID()
        coEvery { pixTransferService.listTransfers("acc-001", 10, 0) } returns PixTransferPage(
            items = listOf(
                PixTransferResult(
                    id = txId,
                    idempotencyKey = "idem-gql-1",
                    sourceAccountId = "acc-001",
                    maskedDestination = "ma***@example.com",
                    amountCents = 4_200L,
                    currency = "BRL",
                    status = PixTransferStatus.PROCESSED,
                    correlationId = "corr-gql-1",
                    duplicate = false,
                ),
            ),
            limit = 10,
            offset = 0,
            totalCount = 7L,
        )

        val query = """
            query {
              pixTransfers(accountId: "acc-001", limit: 10, offset: 0) {
                limit
                offset
                totalCount
                items {
                  id
                  maskedDestination
                  status
                }
              }
            }
        """.trimIndent()

        val doc = dgsQueryExecutor.executeAndGetDocumentContext(query)

        assertEquals(10, doc.read<Int>("data.pixTransfers.limit"))
        assertEquals(0, doc.read<Int>("data.pixTransfers.offset"))
        assertEquals(7, doc.read<Int>("data.pixTransfers.totalCount"))
        assertEquals(txId.toString(), doc.read<String>("data.pixTransfers.items[0].id"))
        assertEquals("ma***@example.com", doc.read<String>("data.pixTransfers.items[0].maskedDestination"))
    }

    @Test
    @WithMockUser(authorities = ["SCOPE_banking:read"])
    fun `batches aliased accountOverview cards into a single DataLoader gRPC call`(): Unit {
        clearMocks(gateway)
        coEvery { gateway.getAccount("acc-001") } returns sampleAccount("acc-001", "Marina Oliveira", 1_245_890L)
        coEvery { gateway.getAccount("acc-002") } coAnswers {
            kotlinx.coroutines.delay(50)
            sampleAccount("acc-002", "Carlos Souza", 540_000L)
        }
        coEvery { gateway.batchGetCards(match { it.toSet() == setOf("acc-001", "acc-002") }) } returns mapOf(
            "acc-001" to listOf(CardSummaryView("card-001", "VISA", "4242", "ACTIVE", 1_500_000L, 312_400L, "BRL")),
            "acc-002" to listOf(CardSummaryView("card-003", "ELO", "1107", "ACTIVE", 800_000L, 190_000L, "BRL")),
        )

        val query = """
            query {
              a1: accountOverview(accountId: "acc-001") {
                accountId
                cards { cardId last4 }
              }
              a2: accountOverview(accountId: "acc-002") {
                accountId
                cards { cardId last4 }
              }
            }
        """.trimIndent()

        val doc = dgsQueryExecutor.executeAndGetDocumentContext(query)

        assertEquals("acc-001", doc.read<String>("data.a1.accountId"))
        assertEquals("card-001", doc.read<String>("data.a1.cards[0].cardId"))
        assertEquals("4242", doc.read<String>("data.a1.cards[0].last4"))
        assertEquals("acc-002", doc.read<String>("data.a2.accountId"))
        assertEquals("card-003", doc.read<String>("data.a2.cards[0].cardId"))
        assertEquals("1107", doc.read<String>("data.a2.cards[0].last4"))
        coVerify(exactly = 1) { gateway.batchGetCards(match { it.toSet() == setOf("acc-001", "acc-002") }) }
    }

    @Test
    @WithMockUser(authorities = ["SCOPE_banking:read"])
    fun `resolves accountOverview with empty cards when batchGetCards returns empty list`(): Unit {
        clearMocks(gateway)
        coEvery { gateway.getAccount("acc-001") } returns sampleAccount("acc-001", "Marina Oliveira", 1_245_890L)
        coEvery { gateway.batchGetCards(listOf("acc-001")) } returns mapOf("acc-001" to emptyList())

        val query = """
            query {
              accountOverview(accountId: "acc-001") {
                accountId
                holderName
                balanceCents
                cards { cardId last4 }
              }
            }
        """.trimIndent()

        val doc = dgsQueryExecutor.executeAndGetDocumentContext(query)

        assertEquals("acc-001", doc.read<String>("data.accountOverview.accountId"))
        assertEquals("Marina Oliveira", doc.read<String>("data.accountOverview.holderName"))
        assertEquals("1245890", doc.read<String>("data.accountOverview.balanceCents"))
        assertTrue(doc.read<List<Any>>("data.accountOverview.cards").isEmpty())
        coVerify(exactly = 1) { gateway.batchGetCards(listOf("acc-001")) }
    }

    @Test
    @WithMockUser(authorities = ["SCOPE_banking:read"])
    fun `isolates missing account alias without cancelling valid sibling or batched cards`(): Unit {
        clearMocks(gateway)
        coEvery { gateway.getAccount("acc-001") } returns sampleAccount("acc-001", "Marina Oliveira", 1_245_890L)
        coEvery { gateway.getAccount("acc-999") } throws AccountNotFoundException("acc-999")
        coEvery { gateway.batchGetCards(listOf("acc-001")) } returns mapOf(
            "acc-001" to listOf(CardSummaryView("card-001", "VISA", "4242", "ACTIVE", 1_500_000L, 312_400L, "BRL")),
        )

        val query = """
            query {
              valid: accountOverview(accountId: "acc-001") {
                accountId
                holderName
                cards { cardId last4 }
              }
              missing: accountOverview(accountId: "acc-999") {
                accountId
                holderName
                cards { cardId last4 }
              }
            }
        """.trimIndent()

        val result = dgsQueryExecutor.execute(query)
        val data = result.getData<Map<String, Any?>>()
        val valid = data["valid"] as Map<*, *>
        val cards = valid["cards"] as List<*>
        val firstCard = cards.single() as Map<*, *>

        assertTrue(result.errors.isEmpty())
        assertEquals("acc-001", valid["accountId"])
        assertEquals("Marina Oliveira", valid["holderName"])
        assertEquals("card-001", firstCard["cardId"])
        assertEquals("4242", firstCard["last4"])
        assertTrue(data.containsKey("missing"))
        assertNull(data["missing"])
        coVerify(exactly = 1) { gateway.batchGetCards(listOf("acc-001")) }
    }

    private fun sampleAccount(id: String, holder: String, balance: Long) = accountResponse {
        accountId = id
        holderName = holder
        maskedDocument = "***.456.789-**"
        branchCode = "0001"
        accountNumber = "102938-4"
        balanceCents = balance
        currency = "BRL"
        status = "ACTIVE"
        updatedAt = "2026-01-15T10:30:00Z"
    }

    @Test
    @WithMockUser(authorities = ["SCOPE_banking:read"])
    fun `returns GraphQL error when pixTransfers bounds are invalid`(): Unit {
        coEvery { pixTransferService.listTransfers("acc-001", 101, 0) } throws
            IllegalArgumentException("limit must be between 1 and 100")

        val query = """
            query {
              pixTransfers(accountId: "acc-001", limit: 101, offset: 0) {
                totalCount
              }
            }
        """.trimIndent()

        val result = dgsQueryExecutor.execute(query)

        assertTrue(result.errors.isNotEmpty())
        assertTrue(result.errors.first().message.contains("limit must be between 1 and 100"))
    }

    @Test
    @WithMockUser(authorities = ["SCOPE_banking:read"])
    fun `rejects excessively deep GraphQL query without invoking CoreBankingGateway`(): Unit {
        clearMocks(gateway)
        val deepQuery = """
            query {
              __schema {
                types {
                  fields {
                    type {
                      ofType {
                        ofType {
                          ofType {
                            ofType {
                              name
                            }
                          }
                        }
                      }
                    }
                  }
                }
              }
            }
        """.trimIndent()

        val result = dgsQueryExecutor.execute(deepQuery)

        assertTrue(result.errors.isNotEmpty())
        assertTrue(
            result.errors.first().message.contains("maximum query depth", ignoreCase = true),
            "Unexpected error message: ${result.errors.first().message}",
        )
        coVerify(exactly = 0) { gateway.getAccount(any()) }
        coVerify(exactly = 0) { gateway.batchGetCards(any()) }
    }

    @Test
    @WithMockUser(authorities = ["SCOPE_banking:read"])
    fun `rejects excessively complex aliased GraphQL query without invoking CoreBankingGateway`(): Unit {
        clearMocks(gateway)
        val aliases = (1..15).joinToString("\n") { idx ->
            """
              a$idx: accountOverview(accountId: "acc-00$idx") {
                accountId
                holderName
                balanceCents
                currency
                cards { cardId brand last4 }
              }
            """.trimIndent()
        }
        val complexQuery = "query {\n$aliases\n}"

        val result = dgsQueryExecutor.execute(complexQuery)

        assertTrue(result.errors.isNotEmpty())
        assertTrue(
            result.errors.first().message.contains("maximum query complexity", ignoreCase = true),
            "Unexpected error message: ${result.errors.first().message}",
        )
        coVerify(exactly = 0) { gateway.getAccount(any()) }
        coVerify(exactly = 0) { gateway.batchGetCards(any()) }
    }
}
