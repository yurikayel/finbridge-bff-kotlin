package dev.finbridge.bff.integration

import com.fasterxml.jackson.databind.ObjectMapper
import dev.finbridge.bff.cache.OverviewCache
import dev.finbridge.bff.domain.AccountOverview
import dev.finbridge.bff.domain.PixTransferRequest
import dev.finbridge.bff.domain.PixTransferStatus
import dev.finbridge.bff.metrics.BffMetrics
import dev.finbridge.bff.pix.PixTransferRepository
import dev.finbridge.bff.pix.PixTransferService
import io.micrometer.core.instrument.MeterRegistry
import kotlinx.coroutines.runBlocking
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.common.serialization.StringDeserializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.kafka.KafkaContainer
import org.testcontainers.utility.DockerImageName
import java.time.Duration
import java.util.Properties
import java.util.UUID

/**
 * End-to-end infrastructure test using real PostgreSQL 16 (Flyway V1), Kafka KRaft, and Redis 7.
 * Runs automatically whenever Docker is available (mandatory in GitHub Actions CI).
 */
@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class FinBridgeIntegrationTest {

    @Autowired
    private lateinit var pixTransferService: PixTransferService

    @Autowired
    private lateinit var pixTransferRepository: PixTransferRepository

    @Autowired
    private lateinit var kafkaTemplate: KafkaTemplate<String, String>

    @Autowired
    private lateinit var overviewCache: OverviewCache

    @Autowired
    private lateinit var objectMapper: ObjectMapper

    @Autowired
    private lateinit var meterRegistry: MeterRegistry

    @Test
    fun `persists idempotent Pix transfer processes Kafka event and routes poison payload to DLT`() = runBlocking {
        val idemKey = "idem-it-${UUID.randomUUID()}"
        val request = PixTransferRequest(
            idempotencyKey = idemKey,
            sourceAccountId = "acc-001",
            destinationKey = "marina@example.com",
            amountCents = 25_000L,
            currency = "BRL",
        )

        val first = pixTransferService.requestTransfer(request, "corr-it-1")
        val duplicate = pixTransferService.requestTransfer(request, "corr-it-2")

        assertFalse(first.duplicate)
        assertTrue(duplicate.duplicate)
        assertEquals(first.id, duplicate.id)
        assertEquals("ma***@example.com", first.maskedDestination)

        val processed = awaitProcessed(idemKey)
        assertEquals(PixTransferStatus.PROCESSED, processed.status)

        val beforeDltCount = dltCount("processing_error")
        val poisonKey = "poison-${UUID.randomUUID()}"
        val poisonPayload = objectMapper.writeValueAsString(
            mapOf(
                "transferId" to UUID.randomUUID().toString(),
                "idempotencyKey" to poisonKey,
                "sourceAccountId" to "acc-001",
                "maskedDestination" to "***",
                "amountCents" to 0,
                "currency" to "BRL",
                "correlationId" to "corr-dlt",
            ),
        )
        kafkaTemplate.send("pix.transfer.requested", poisonKey, poisonPayload).get()

        val dltRecord = pollForDltRecord(poisonKey)
        assertNotNull(dltRecord, "Expected poison event to land on pix.transfer.requested.DLT")
        assertEquals(beforeDltCount + 1.0, awaitDltCount("processing_error", beforeDltCount + 1.0))
    }

    @Test
    fun `consumes malformed Pix payload from DLT and increments Prometheus metric`(): Unit = runBlocking {
        val beforeDltCount = dltCount("malformed_payload")
        val poisonKey = "malformed-${UUID.randomUUID()}"
        val malformedPayload = """{"destinationKey":"secret@example.com", broken"""

        kafkaTemplate.send("pix.transfer.requested", poisonKey, malformedPayload).get()

        val dltRecord = pollForDltRecord(poisonKey)
        assertNotNull(dltRecord, "Expected malformed event to land on pix.transfer.requested.DLT")
        assertEquals(beforeDltCount + 1.0, awaitDltCount("malformed_payload", beforeDltCount + 1.0))
    }

    @Test
    fun `caches non-partial overview in real Redis and skips partial payloads`() = runBlocking {
        val accountId = "acc-redis-${UUID.randomUUID()}"
        assertNull(overviewCache.get(accountId))

        val partial = AccountOverview(
            accountId = accountId,
            holderName = "Rafael Mendes",
            maskedDocument = "***.987.654-**",
            branchCode = "0001",
            accountNumber = "554433-2",
            balanceCents = 489_050L,
            currency = "BRL",
            status = "ACTIVE",
            updatedAt = "2026-01-15T10:31:00Z",
            cards = emptyList(),
            partial = true,
            degradedSections = listOf("cards"),
        )
        overviewCache.put(partial)
        assertNull(overviewCache.get(accountId))

        val complete = partial.copy(partial = false, degradedSections = emptyList())
        overviewCache.put(complete)
        val cached = overviewCache.get(accountId)
        assertNotNull(cached)
        assertEquals("HIT", cached?.cacheStatus)
    }

    @Test
    fun `lists paginated LGPD masked Pix transfers from PostgreSQL`(): Unit = runBlocking {
        val accountId = "acc-hist-${UUID.randomUUID().toString().take(8)}"
        val first = pixTransferService.requestTransfer(
            PixTransferRequest("idem-h1-${UUID.randomUUID()}", accountId, "marina@example.com", 1_000L),
            "corr-h1",
        )
        kotlinx.coroutines.delay(10L)
        val second = pixTransferService.requestTransfer(
            PixTransferRequest("idem-h2-${UUID.randomUUID()}", accountId, "12345678901", 2_000L),
            "corr-h2",
        )

        val page1 = pixTransferService.listTransfers(accountId, limit = 1, offset = 0)
        val page2 = pixTransferService.listTransfers(accountId, limit = 1, offset = 1)

        assertEquals(2L, page1.totalCount)
        assertEquals(1, page1.items.size)
        assertEquals(second.id, page1.items.single().id)
        assertEquals("***.456.789-**", page1.items.single().maskedDestination)
        assertEquals(first.id, page2.items.single().id)
        assertEquals("ma***@example.com", page2.items.single().maskedDestination)
    }

    private suspend fun awaitProcessed(idempotencyKey: String) = run {
        val deadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < deadline) {
            val row = pixTransferRepository.findByIdempotencyKey(idempotencyKey)
            if (row?.status == PixTransferStatus.PROCESSED) return@run row
            kotlinx.coroutines.delay(250L)
        }
        error("Timed out waiting for Pix transfer $idempotencyKey to reach PROCESSED")
    }

    private fun dltCount(reason: String): Double =
        meterRegistry.find(BffMetrics.PIX_DLT_METRIC)
            .tag("reason", reason)
            .counter()
            ?.count() ?: 0.0

    private suspend fun awaitDltCount(reason: String, expected: Double): Double {
        val deadline = System.currentTimeMillis() + 15_000L
        while (System.currentTimeMillis() < deadline) {
            val current = dltCount(reason)
            if (current >= expected) return current
            kotlinx.coroutines.delay(250L)
        }
        error("Timed out waiting for ${BffMetrics.PIX_DLT_METRIC}{reason=$reason} to reach $expected (actual=${dltCount(reason)})")
    }

    private fun pollForDltRecord(expectedKey: String): String? {
        val props = Properties().apply {
            put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.bootstrapServers)
            put(ConsumerConfig.GROUP_ID_CONFIG, "dlt-verifier-${UUID.randomUUID()}")
            put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest")
            put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer::class.java.name)
            put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer::class.java.name)
        }
        KafkaConsumer<String, String>(props).use { consumer ->
            consumer.subscribe(listOf("pix.transfer.requested.DLT"))
            val deadline = System.currentTimeMillis() + 15_000L
            while (System.currentTimeMillis() < deadline) {
                val records = consumer.poll(Duration.ofMillis(500))
                val match = records.firstOrNull { it.key() == expectedKey }
                if (match != null) return match.value()
            }
        }
        return null
    }

    companion object {
        @Container
        @JvmStatic
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:16-alpine")
            .withDatabaseName("finbridge")
            .withUsername("finbridge")
            .withPassword("finbridge")

        @Container
        @JvmStatic
        val kafka: KafkaContainer = KafkaContainer(DockerImageName.parse("apache/kafka:3.8.0"))

        @Container
        @JvmStatic
        val redis: GenericContainer<*> = GenericContainer(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379)

        @DynamicPropertySource
        @JvmStatic
        fun registerProperties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url", postgres::getJdbcUrl)
            registry.add("spring.datasource.username", postgres::getUsername)
            registry.add("spring.datasource.password", postgres::getPassword)
            registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers)
            registry.add("spring.data.redis.host", redis::getHost)
            registry.add("spring.data.redis.port") { redis.getMappedPort(6379) }
            registry.add("finbridge.security.jwt-hs256-secret") {
                "finbridge-integration-test-signing-key-32bytes-min"
            }
        }
    }
}
