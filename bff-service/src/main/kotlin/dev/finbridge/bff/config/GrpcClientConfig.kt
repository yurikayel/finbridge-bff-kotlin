package dev.finbridge.bff.config

import dev.finbridge.banking.v1.AccountServiceGrpcKt
import dev.finbridge.banking.v1.CardServiceGrpcKt
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import jakarta.annotation.PreDestroy
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.util.concurrent.TimeUnit

@Configuration
class GrpcClientConfig(
    @Value("\${finbridge.grpc.host:localhost}") private val host: String,
    @Value("\${finbridge.grpc.port:9090}") private val port: Int,
) {
    private var managedChannel: ManagedChannel? = null

    @Bean
    fun coreBankingChannel(): ManagedChannel {
        val channel = ManagedChannelBuilder.forAddress(host, port)
            .usePlaintext()
            .build()
        managedChannel = channel
        return channel
    }

    @Bean
    fun accountServiceStub(channel: ManagedChannel): AccountServiceGrpcKt.AccountServiceCoroutineStub =
        AccountServiceGrpcKt.AccountServiceCoroutineStub(channel)

    @Bean
    fun cardServiceStub(channel: ManagedChannel): CardServiceGrpcKt.CardServiceCoroutineStub =
        CardServiceGrpcKt.CardServiceCoroutineStub(channel)

    @PreDestroy
    fun shutdown() {
        managedChannel?.shutdown()?.awaitTermination(3, TimeUnit.SECONDS)
    }
}
