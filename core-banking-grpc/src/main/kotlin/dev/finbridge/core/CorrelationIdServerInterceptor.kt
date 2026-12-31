package dev.finbridge.core

import io.grpc.Context
import io.grpc.Contexts
import io.grpc.Metadata
import io.grpc.ServerCall
import io.grpc.ServerCallHandler
import io.grpc.ServerInterceptor
import org.slf4j.LoggerFactory

class CorrelationIdServerInterceptor(
    private val onCorrelationId: ((String?) -> Unit)? = null,
) : ServerInterceptor {
    private val logger = LoggerFactory.getLogger(javaClass)

    override fun <ReqT, RespT> interceptCall(
        call: ServerCall<ReqT, RespT>,
        headers: Metadata,
        next: ServerCallHandler<ReqT, RespT>,
    ): ServerCall.Listener<ReqT> {
        val correlationId = sanitize(headers.get(CORRELATION_ID_KEY))
        onCorrelationId?.invoke(correlationId)
        logger.info(
            "gRPC call method={} correlationId={}",
            call.methodDescriptor.fullMethodName,
            correlationId ?: "none",
        )
        val context = Context.current().withValue(CORRELATION_ID_CTX_KEY, correlationId)
        return Contexts.interceptCall(context, call, headers, next)
    }

    companion object {
        const val HEADER_NAME = "x-correlation-id"
        const val MAX_LENGTH = 128

        val CORRELATION_ID_KEY: Metadata.Key<String> =
            Metadata.Key.of(HEADER_NAME, Metadata.ASCII_STRING_MARSHALLER)

        val CORRELATION_ID_CTX_KEY: Context.Key<String?> =
            Context.key(HEADER_NAME)

        fun sanitize(raw: String?): String? =
            raw?.trim()
                ?.filter { it.code in 0x20..0x7E }
                ?.take(MAX_LENGTH)
                ?.takeIf { it.isNotEmpty() }
    }
}
