package dev.finbridge.core

import dev.finbridge.banking.v1.AccountResponse
import dev.finbridge.banking.v1.AccountServiceGrpcKt
import dev.finbridge.banking.v1.GetAccountRequest
import io.grpc.Status
import io.grpc.StatusException

class AccountGrpcService(
    private val accounts: Map<String, AccountResponse> = CoreBankingData.accounts,
) : AccountServiceGrpcKt.AccountServiceCoroutineImplBase() {

    override suspend fun getAccount(request: GetAccountRequest): AccountResponse {
        val accountId = request.accountId.trim()
        if (accountId.isEmpty()) {
            throw StatusException(Status.INVALID_ARGUMENT.withDescription("account_id must not be blank"))
        }
        return accounts[accountId]
            ?: throw StatusException(Status.NOT_FOUND.withDescription("Account not found: $accountId"))
    }
}
