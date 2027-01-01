package dev.finbridge.bff.metrics

import io.micrometer.core.instrument.MeterRegistry
import org.springframework.stereotype.Component

@Component
class BffMetrics(
    private val meterRegistry: MeterRegistry,
) {
    fun recordPixTransfer(outcome: String) {
        meterRegistry.counter(PIX_TRANSFERS_METRIC, "outcome", outcome).increment()
    }

    fun recordPixDlt(reason: String) {
        meterRegistry.counter(PIX_DLT_METRIC, "reason", reason).increment()
    }

    fun recordCacheResult(result: String) {
        meterRegistry.counter(CACHE_METRIC, "result", result).increment()
    }

    fun recordGrpcDegraded(section: String) {
        meterRegistry.counter(GRPC_DEGRADED_METRIC, "section", section).increment()
    }

    fun recordRateLimitRejected(route: String) {
        meterRegistry.counter(RATE_LIMIT_REJECTED_METRIC, "route", route).increment()
    }

    companion object {
        const val PIX_TRANSFERS_METRIC = "finbridge_pix_transfers_total"
        const val PIX_DLT_METRIC = "finbridge_pix_dlt_total"
        const val CACHE_METRIC = "finbridge_bff_cache_total"
        const val GRPC_DEGRADED_METRIC = "finbridge_grpc_degraded_total"
        const val RATE_LIMIT_REJECTED_METRIC = "finbridge_rate_limit_rejected_total"
    }
}
