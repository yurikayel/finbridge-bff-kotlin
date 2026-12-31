package dev.finbridge.bff.util

import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.server.ServerWebExchange
import org.springframework.web.server.WebFilter
import org.springframework.web.server.WebFilterChain
import reactor.core.publisher.Mono
import reactor.util.context.Context
import java.util.UUID

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class CorrelationIdWebFilter : WebFilter {

    override fun filter(exchange: ServerWebExchange, chain: WebFilterChain): Mono<Void> {
        val incoming = exchange.request.headers.getFirst(HEADER_NAME)
        val correlationId = sanitize(incoming) ?: UUID.randomUUID().toString()
        exchange.attributes[ATTRIBUTE_NAME] = correlationId
        exchange.response.headers.set(HEADER_NAME, correlationId)
        return chain.filter(exchange).contextWrite(Context.of(ATTRIBUTE_NAME, correlationId))
    }

    companion object {
        const val HEADER_NAME = "X-Correlation-Id"
        const val ATTRIBUTE_NAME = "correlationId"
        const val MAX_LENGTH = 128

        fun sanitize(raw: String?): String? =
            raw?.trim()
                ?.filter { it.code in 0x20..0x7E }
                ?.take(MAX_LENGTH)
                ?.takeIf { it.isNotEmpty() }
    }
}
