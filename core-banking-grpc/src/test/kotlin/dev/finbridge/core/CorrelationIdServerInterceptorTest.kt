package dev.finbridge.core

import dev.finbridge.banking.v1.AccountResponse
import dev.finbridge.banking.v1.AccountServiceGrpcKt
import dev.finbridge.banking.v1.GetAccountRequest
import dev.finbridge.banking.v1.accountResponse
import dev.finbridge.banking.v1.getAccountRequest
import io.grpc.Metadata
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import io.grpc.stub.MetadataUtils
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CorrelationIdServerInterceptorTest {

    @Test
    fun `captures incoming x-correlation-id header into callback and gRPC Context`(): Unit = runBlocking {
        val capturedCallback = mutableListOf<String?>()
        val capturedContext = mutableListOf<String?>()
        val service = object : AccountServiceGrpcKt.AccountServiceCoroutineImplBase() {
            override suspend fun getAccount(request: GetAccountRequest): AccountResponse {
                capturedContext += CorrelationIdServerInterceptor.CORRELATION_ID_CTX_KEY.get()
                return accountResponse { accountId = request.accountId }
            }
        }
        val serverName = InProcessServerBuilder.generateName()
        val server = InProcessServerBuilder.forName(serverName)
            .directExecutor()
            .intercept(CorrelationIdServerInterceptor { capturedCallback += it })
            .addService(service)
            .build()
            .start()
        val channel = InProcessChannelBuilder.forName(serverName).directExecutor().build()

        try {
            val headers = Metadata().apply {
                put(CorrelationIdServerInterceptor.CORRELATION_ID_KEY, "trace-server-42")
            }
            val stub = AccountServiceGrpcKt.AccountServiceCoroutineStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers))
            stub.getAccount(getAccountRequest { accountId = "acc-001" })

            assertEquals(listOf("trace-server-42"), capturedCallback)
            assertEquals(listOf("trace-server-42"), capturedContext)
        } finally {
            channel.shutdownNow()
            server.shutdownNow()
        }
    }

    @Test
    fun `handles missing and sanitized x-correlation-id headers safely`(): Unit = runBlocking {
        val captured = mutableListOf<String?>()
        val serverName = InProcessServerBuilder.generateName()
        val server = InProcessServerBuilder.forName(serverName)
            .directExecutor()
            .intercept(CorrelationIdServerInterceptor { captured += it })
            .addService(AccountGrpcService())
            .build()
            .start()
        val channel = InProcessChannelBuilder.forName(serverName).directExecutor().build()

        try {
            val stub = AccountServiceGrpcKt.AccountServiceCoroutineStub(channel)
            val response = stub.getAccount(getAccountRequest { accountId = "acc-001" })

            val dirty = "  trace-\u0007-ok-" + "a".repeat(200)
            val sanitized = CorrelationIdServerInterceptor.sanitize(dirty)!!
            val blank = CorrelationIdServerInterceptor.sanitize("   \t\n  ")

            assertEquals("acc-001", response.accountId)
            assertEquals(listOf<String?>(null), captured)
            assertNull(blank)
            assertTrue(sanitized.startsWith("trace--ok-"))
            assertEquals(CorrelationIdServerInterceptor.MAX_LENGTH, sanitized.length)
        } finally {
            channel.shutdownNow()
            server.shutdownNow()
        }
    }
}
