# On-Call Playbook — FinBridge BFF

Quick triage procedures for the five primary failure modes of `bff-service`.

> **Observability-as-Code:** Alert rules (`observability/prometheus-alerts.yml`) and the Grafana v10+ dashboard (`observability/grafana-dashboard.json`) reference the metrics scraped from `/actuator/prometheus` (`finbridge_grpc_degraded_total`, `finbridge_pix_transfers_total`, `finbridge_pix_dlt_total`, `finbridge_bff_cache_total`, `finbridge_rate_limit_rejected_total`, and `http_server_requests_seconds_bucket`). They are versioned and statically validated in CI — import them into your Prometheus/Grafana stack before relying on automated paging.

## 1. `CardService` Circuit Breaker Open / Degraded Responses

**Symptoms:**
- Account overview returns `200 OK` with `"partial": true` and `"degradedSections": ["cards"]`.
- Logs show `CardService degraded for accountId=...`.

**Triage:**
1. Check `core-banking-grpc` pod health and latency (`GRPC_PORT=9090`).
2. Verify `CARD_FAULT_MODE` / `CARD_DELAY_MS` are unset outside chaos tests.
3. Inspect Prometheus metrics at `/actuator/prometheus` for `resilience4j_circuitbreaker_state{name="cardService"}`.
4. Note: partial responses are intentionally **not cached** in Redis, so full card data resumes immediately once the breaker closes after `CARD_OPEN_WAIT_SECONDS`.

## 2. Kafka DLT Growth (`pix.transfer.requested.DLT`)

**Symptoms:**
- Transfers remain in `PENDING` status in `pix_transfers`.
- Message count increases on `pix.transfer.requested.DLT`.

**Triage:**
1. Inspect the DLT record key (`idempotencyKey`), correlation ID, and exception headers.
2. Common causes: malformed JSON payload, non-positive `amountCents`, or transient PostgreSQL connectivity failure exhausting the `FixedBackOff(200ms, 2 attempts)` retry budget.
3. Fix the root cause (or schema mismatch), then replay valid records using the same `idempotencyKey` — database writes are idempotent via the unique constraint on `pix_transfers.idempotency_key`.

## 3. Redis Outage (Fail-Open Cache)

**Symptoms:**
- Logs show `Redis read failed (fail-open)` or `Redis write failed (fail-open)`.
- `cacheStatus` stays `MISS`, and latency to `core-banking-grpc` rises.

**Triage:**
1. Customer reads continue to succeed because `OverviewCache` fails open after `spring.data.redis.timeout` (`300ms`).
2. Check Redis pod health, memory pressure, and NetworkPolicy egress on port `6379`.
3. Watch `core-banking-grpc` CPU/connection load while cache is bypassed; scale `core-banking-grpc` if needed during prolonged outage.

## 4. PostgreSQL / Flyway Startup Failure

**Symptoms:**
- `bff-service` fails `/actuator/health/readiness` or crashes on boot with Flyway checksum/connection errors.

**Triage:**
1. Confirm `DB_URL`, `DB_USER`, and `DB_PASSWORD` secret keys exist in namespace `finbridge`.
2. Verify NetworkPolicy allows egress to port `5432` in `data-services`.
3. Never edit an already-applied migration (`V1__pix_transfers.sql`); add a new forward migration (`V2__...sql`) for schema changes.

## 5. Rate Limit Rejections (HTTP 429)

**Symptoms:**
- Callers on `/api/v1/**` or `/graphql` receive `429 Too Many Requests` (`application/problem+json`) with `Retry-After` and `X-RateLimit-Remaining: 0`.
- `finbridge_rate_limit_rejected_total{route="api|graphql"}` increases (`/actuator/**` probes are always bypassed).

**Triage:**
1. Check `route` label (`api` vs `graphql`) and correlate with gateway/Apigee SpikeArrest and client retry storms.
2. Confirm whether `RATE_LIMIT_RPS` (default `100.0`) and `RATE_LIMIT_BURST` (default `200`) match current replica traffic; adjust via ConfigMap/env only if traffic is legitimate.
3. Clients should honor `Retry-After` with jittered backoff; setting `RATE_LIMIT_RPS=0` or `RATE_LIMIT_BURST=0` disables the in-process limiter during emergency mitigation.

## Architecture Decisions

- [ADR-0001: GraphQL DataLoader Level-1 Batching and Partial-Failure Isolation](ADR-0001-dataloader-batching.md) — explains the `graphql-java 22.3` `PerLevelDataLoaderDispatchStrategy` N+1 fix (`AccountsDataLoader`), `supervisorScope` sibling isolation, and missing vs unexpected error semantics.
