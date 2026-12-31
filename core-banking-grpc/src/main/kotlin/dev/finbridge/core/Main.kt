package dev.finbridge.core

import io.grpc.Server
import io.grpc.ServerBuilder
import io.grpc.Status
import org.slf4j.LoggerFactory

private val logger = LoggerFactory.getLogger("CoreBankingGrpcMain")

fun buildServer(
    port: Int,
    faultInjector: CardFaultInjector = CardFaultInjector.NONE,
    onCorrelationId: ((String?) -> Unit)? = null,
): Server =
    ServerBuilder.forPort(port)
        .intercept(CorrelationIdServerInterceptor(onCorrelationId))
        .addService(AccountGrpcService())
        .addService(CardGrpcService(faultInjector = faultInjector))
        .build()

fun resolveFaultInjector(mode: String?, delayMs: Long): CardFaultInjector = when {
    mode.equals("unavailable", ignoreCase = true) ->
        CardFaultInjector.failingWith(Status.UNAVAILABLE.withDescription("Injected card outage"))
    delayMs > 0 -> CardFaultInjector.delaying(delayMs)
    else -> CardFaultInjector.NONE
}

fun main() {
    val port = System.getenv("GRPC_PORT")?.toIntOrNull() ?: 9090
    val faultMode = System.getenv("CARD_FAULT_MODE")
    val delayMs = System.getenv("CARD_DELAY_MS")?.toLongOrNull() ?: 0L

    val server = buildServer(port, resolveFaultInjector(faultMode, delayMs)).start()
    logger.info("Core Banking gRPC server listening on port {} (faultMode={}, delayMs={})", port, faultMode ?: "none", delayMs)

    Runtime.getRuntime().addShutdownHook(Thread {
        logger.info("Shutting down Core Banking gRPC server")
        server.shutdown()
    })
    server.awaitTermination()
}
