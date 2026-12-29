package dev.finbridge.bff.api

import dev.finbridge.bff.domain.AccountNotFoundException
import dev.finbridge.bff.util.CorrelationIdWebFilter
import io.grpc.StatusException
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.bind.support.WebExchangeBindException
import org.springframework.web.server.ServerWebExchange
import java.net.URI

/**
 * Emits RFC 7807 ProblemDetail payloads without leaking internal stack traces or PII.
 */
@RestControllerAdvice
class ApiExceptionHandler {

    @ExceptionHandler(AccountNotFoundException::class)
    fun handleAccountNotFound(ex: AccountNotFoundException, exchange: ServerWebExchange): ProblemDetail =
        problem(HttpStatus.NOT_FOUND, "Account not found", ex.message ?: "Account unavailable", exchange)

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleBadRequest(ex: IllegalArgumentException, exchange: ServerWebExchange): ResponseEntity<ProblemDetail> {
        val detail = problem(HttpStatus.BAD_REQUEST, "Invalid request", ex.message ?: "Invalid request", exchange)
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
            .contentType(MediaType.APPLICATION_PROBLEM_JSON)
            .body(detail)
    }

    @ExceptionHandler(WebExchangeBindException::class)
    fun handleValidation(ex: WebExchangeBindException, exchange: ServerWebExchange): ProblemDetail {
        val summary = ex.bindingResult.fieldErrors.joinToString("; ") { "${it.field}: ${it.defaultMessage}" }
        return problem(HttpStatus.BAD_REQUEST, "Validation failed", summary.ifBlank { "Invalid request" }, exchange)
    }

    @ExceptionHandler(StatusException::class)
    fun handleGrpcStatus(ex: StatusException, exchange: ServerWebExchange): ProblemDetail =
        problem(HttpStatus.BAD_GATEWAY, "Upstream core banking error", "Code: ${ex.status.code}", exchange)

    private fun problem(
        status: HttpStatus,
        title: String,
        detail: String,
        exchange: ServerWebExchange,
    ): ProblemDetail {
        val pd = ProblemDetail.forStatusAndDetail(status, detail)
        pd.title = title
        pd.type = URI.create("https://finbridge.example/problems/${status.value()}")
        val correlationId = exchange.getAttribute<String>(CorrelationIdWebFilter.ATTRIBUTE_NAME)
        if (correlationId != null) pd.setProperty("correlationId", correlationId)
        return pd
    }
}
