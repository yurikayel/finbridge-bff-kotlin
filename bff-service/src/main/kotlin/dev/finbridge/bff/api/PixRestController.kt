package dev.finbridge.bff.api

import dev.finbridge.bff.domain.PixTransferRequest
import dev.finbridge.bff.domain.PixTransferResult
import dev.finbridge.bff.pix.PixTransferService
import dev.finbridge.bff.util.CorrelationIdWebFilter
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ServerWebExchange
import java.util.UUID

@RestController
@RequestMapping("/api/v1/pix")
class PixRestController(
    private val pixTransferService: PixTransferService,
) {
    @PostMapping("/transfers")
    suspend fun requestTransfer(
        @Valid @RequestBody request: PixTransferRequest,
        exchange: ServerWebExchange,
    ): ResponseEntity<PixTransferResult> {
        val correlationId = exchange.getAttribute<String>(CorrelationIdWebFilter.ATTRIBUTE_NAME)
            ?: UUID.randomUUID().toString()
        val result = pixTransferService.requestTransfer(request, correlationId)
        val status = if (result.duplicate) HttpStatus.OK else HttpStatus.ACCEPTED
        return ResponseEntity.status(status).body(result)
    }
}
