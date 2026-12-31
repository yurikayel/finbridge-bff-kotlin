# ADR-0001: GraphQL DataLoader Level-1 Batching and Partial-Failure Isolation

- **Status:** Accepted
- **Date:** 2026-12-31
- **Stack:** Netflix DGS `10.0.4`, `graphql-java 22.3`, `java-dataloader 3.3.0`, Kotlin Coroutines
- **References:** PR `#7` (`AccountsDataLoader`), PR `#8` (`supervisorScope` isolation)

## Context

`Query.accountOverview(accountId: ID!): AccountOverview` resolves account details from `AccountService.GetAccount`, while nested `AccountOverview.cards` resolves card summaries in batch via `CardsDataLoader` calling `CardService.BatchGetCardSummaries`.

When PR `#7` added an aliased multi-account GraphQL test with a 50ms latency skew between `acc-001` and `acc-002`, it exposed a real execution-timing race in `graphql-java 22.3`'s `PerLevelDataLoaderDispatchStrategy`:

- Returning a `Mono<AccountOverview>` directly from `AccountDataFetcher.accountOverview` allowed the faster alias (`acc-001`) to finish execution level 1 and trigger level-2 `CardsDataLoader` dispatch before the slower sibling alias (`acc-002`) completed level 1.
- The single intended `BatchGetCardSummaries` RPC split into separate calls per account, reintroducing an N+1 query under real-world latency variance.

## Decision

1. **Level-1 alignment via `AccountsDataLoader` (PR `#7`):** Route `Query.accountOverview` through a `MappedBatchLoader<String, AccountOverview>` registered as `"accounts"`. Both aliases now complete through the same level-1 batch loader boundary before `PerLevelDataLoaderDispatchStrategy` flushes level-2 `"cards"` keys, guaranteeing a single `BatchGetCardSummaries` call even with latency skew.
2. **Coroutine supervision via `supervisorScope` (PR `#8`):** Use `supervisorScope` instead of `coroutineScope` inside `AccountsDataLoader.load(keys)` so a failing child coroutine does not cancel sibling in-flight gRPC fetches.
3. **Per-key handling of missing accounts:** `fetchAccountOrNull` catches `AccountNotFoundException` per key and returns `null`. Because `MappedBatchLoader` omits absent keys from its returned map and `accountOverview` is nullable in `schema.graphqls`, a missing alias resolves to `data.<alias>: null` with zero GraphQL errors, zero sibling cancellation, and no key forwarded to `CardsDataLoader`.
4. **Honest propagation of unexpected errors:** Non-`AccountNotFoundException` failures (and `CancellationException`) are intentionally re-thrown rather than swallowed as `null`, so backend outages are never silently disguised as missing accounts. While `supervisorScope` prevents cancelling running sibling coroutines during execution, `MappedBatchLoader<String, AccountOverview>` with `.awaitAll()` still fails the batch `CompletionStage` with the first unexpected exception. If mixed valid/error responses for unexpected RPC failures are required in the future, migrate `AccountsDataLoader` to `org.dataloader.Try<AccountOverview>` per key.

## Consequences

- **Positive:** Eliminates the `PerLevelDataLoaderDispatchStrategy` N+1 race under skewed account latencies (verified by `batches aliased accountOverview cards into a single DataLoader gRPC call`).
- **Positive:** Isolates missing accounts in aliased queries while preserving sibling data and batched cards (verified by `isolates missing account alias without cancelling valid sibling or batched cards`).
- **Positive:** Preserves `schema.graphqls` nullability, `AccountDataFetcher` contract, and `CardService` graceful degradation (`batchGetCards` fallback returns empty lists).
- **Trade-off:** Unexpected non-not-found exceptions in `AccountsDataLoader` fail the level-1 batch until a per-key `Try<AccountOverview>` contract is introduced.
