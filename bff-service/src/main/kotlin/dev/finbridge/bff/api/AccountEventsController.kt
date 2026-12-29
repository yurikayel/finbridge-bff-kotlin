package dev.finbridge.bff.api

import dev.finbridge.bff.domain.PixTransferEvent
import dev.finbridge.bff.pix.PixEventHub
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.springframework.http.MediaType
import org.springframework.http.codec.ServerSentEvent
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/accounts")
class AccountEventsController(
    private val eventHub: PixEventHub,
) {
    @GetMapping("/{id}/events", produces = [MediaType.TEXT_EVENT_STREAM_VALUE])
    fun streamEvents(@PathVariable id: String): Flow<ServerSentEvent<PixTransferEvent>> {
        val accountId = id.trim()
        require(ACCOUNT_ID_PATTERN.matches(accountId)) { "Invalid account id" }
        return eventHub.subscribe(accountId).map { event ->
            ServerSentEvent.builder(event)
                .id(event.transferId)
                .event("pix-transfer")
                .build()
        }
    }

    companion object {
        private val ACCOUNT_ID_PATTERN = Regex("^[a-zA-Z0-9_-]{1,64}$")
    }
}
