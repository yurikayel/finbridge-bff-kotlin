# FinBridge Banking BFF (Kotlin)

A reactive Backend-for-Frontend (`bff-service`) and gRPC Core Banking simulator (`core-banking-grpc`) built with **Kotlin 2.1**, **Spring Boot 3.4**, **WebFlux/Coroutines**, **Netflix DGS 10 GraphQL**, **gRPC-Kotlin**, **Apache Kafka (KRaft)**, **Redis 7**, **PostgreSQL 16 (Flyway)**, **Spring Security OAuth2 JWT**, an **Apigee X API proxy bundle**, and **Kubernetes** manifests.

All accounts, cards, and Pix transfers use strictly fictional demo data (`acc-001`, `acc-002`).

## Live GraphQL Preview

![GraphiQL executing accountOverview(accountId: "acc-001") against the live DGS GraphQL BFF and core-banking-grpc server](docs/assets/graphiql-overview.png)

*Captured in GraphiQL 3.8.3 against the live Netflix DGS GraphQL endpoint (`AccountDataFetcher` + `CardsDataLoader`) wired over TCP gRPC to `:core-banking-grpc` with fictional data (`acc-001`). Authentication used an ephemeral HS256 JWT (`SCOPE_banking:read`, not shown); `GRAPHIQL_ENABLED` defaults to `false` outside local dev.*

## Architecture

```mermaid
flowchart LR
    Client["Web / Mobile Client"] -->|HTTPS + OAuth2 JWT| Apigee["Apigee X Proxy<br/>(VerifyJWT, SpikeArrest, Quota)"]
    Apigee -->|X-Correlation-Id| BFF["bff-service<br/>(Spring WebFlux + Coroutines + DGS GraphQL)"]

    BFF -->|Reactive Cache Fail-Open| Redis[("Redis 7<br/>15s TTL")]
    BFF -->|gRPC Coroutines| CoreAcc["core-banking-grpc<br/>AccountService"]
    BFF -->|Resilience4j CB + Retry + Timeout| CoreCard["core-banking-grpc<br/>CardService"]
    BFF -->|Flyway V1 Idempotent Write| PG[("PostgreSQL 16<br/>pix_transfers")]
    BFF -->|Publish| Kafka["Apache Kafka (KRaft)<br/>pix.transfer.requested"]
    Kafka -->|Consume / Update Status| BFF
    BFF -->|MutableSharedFlow SSE| Client
    Kafka -.->|After Retries| DLT["pix.transfer.requested.DLT"]
    DLT -->|Consume / LGPD Log + Metric| BFF
```

## Modules

| Module | Purpose |
| :--- | :--- |
| `:contracts-proto` | Proto3 contract (`banking.proto`) generating Java and `grpc-kotlin` Coroutines stubs (`AccountService`, `CardService` including `BatchGetCardSummaries`). |
| `:core-banking-grpc` | Standalone gRPC server with fictional accounts/cards, LGPD-safe `x-correlation-id` capture interceptor (`CorrelationIdServerInterceptor`), and injectable fault/delay seam (`CARD_FAULT_MODE=unavailable`, `CARD_DELAY_MS`). |
| `:bff-service` | Spring Boot 3.4 WebFlux BFF exposing REST, Netflix DGS GraphQL (with level-1 `AccountsDataLoader`, batched `CardsDataLoader`, and query depth/complexity DoS guards; see [ADR-0001](docs/ADR-0001-dataloader-batching.md)), HTTP → Reactor Context → Coroutines → gRPC `X-Correlation-Id` propagation, Resilience4j fallback (`partial: true`), reactive Redis cache (fail-open), PostgreSQL/Flyway idempotent Pix ledger, Kafka producer/consumer + DLT, OAuth2 JWT verification, LGPD masking, and Actuator probes/Prometheus metrics. |

## Platform Artifacts

- **`apigee/apiproxy/`**: Apigee X proxy bundle (`VerifyJWT`, `SpikeArrest`, `Quota`, `AM-AssignCorrelationId`, `RF-Rfc7807`).
  - **Honest runtime note:** Apigee X is a managed Google Cloud runtime with no official local Docker emulator. This bundle is statically validated in CI with `apigeelint` (**0 Errors, 0 Warnings**).
- **`k8s/`**: Namespace (`restricted` Pod Security), ConfigMap, non-root `readOnlyRootFilesystem` Deployment with liveness/readiness probes, Service, HPA, PDB, and NetworkPolicy. Validated in CI with `kubeconform -strict` (**7/7 resources valid**).
- **`docs/openapi.yaml`**: Committed OpenAPI 3.1 contract documenting all REST endpoints, RFC 7807 `ProblemDetail`, pagination bounds (`limit` `1..100`, `offset >= 0`), and `bearerAuth` OAuth2 JWT security. Offline route-parity validated against the Kotlin controllers in CI.
- **`observability/`**: Observability-as-Code artifacts validated offline in CI (JSON/YAML syntax + exact metric-name checks against `BffMetrics.kt` and `application.yml`, **not deployed to a live Prometheus/Grafana cluster**):
  - `observability/prometheus-alerts.yml`: Alert rules for `finbridge_grpc_degraded_total`, `finbridge_pix_transfers_total{outcome="failed"}`, `finbridge_pix_dlt_total`, `finbridge_bff_cache_total{result="error"}`, `finbridge_rate_limit_rejected_total`, and `http_server_requests_seconds_bucket`.
  - `observability/grafana-dashboard.json`: Grafana v10+ (`schemaVersion: 39`) dashboard referencing those same exported metrics.
- **`docker-compose.yml`**: Full local stack with `postgres:16-alpine`, `redis:7-alpine`, `apache/kafka:3.8.0` (KRaft, aligned with the Testcontainers pin), `core-banking-grpc`, and `bff-service`.

## Quick Start

### 1. Build & Test (JDK 21)

```bash
python3 scripts/check_hardening.py
./gradlew check --no-daemon
```

- **Hardening v3.2 static gate (`scripts/check_hardening.py`):** Runs in CI (`build-and-test`) using a Kotlin tokenizer and balanced-delimiter structural analyzer (fallback for `detekt 1.23.8`, which is compiled against Kotlin `2.0.21` and fails at runtime under Kotlin `2.1.0`). Enforces non-comment limits: `LongMethod` `<= 30` (prod) / `<= 45` (test), `LongParameterList` `<= 5` (ignoring `data class` primary constructors to match Detekt defaults for contract DTOs), `NestedBlockDepth` `<= 4`, `CyclomaticComplexMethod` `<= 15`, and `LargeClass` `<= 350`.
- Unit tests cover LGPD masking, Resilience4j circuit-breaker degradation (`partial: true`, `degradedSections: ["cards"]`), real in-process gRPC stubs, OAuth2 JWT scope enforcement (`401`/`403`/`200`/`202`), paginated Pix history bounds (`400` RFC 7807 on invalid `limit`/`offset`/account ID), Kafka DLT consumption (`PixDltConsumer` LGPD masking and non-throwing malformed payload handling), custom Micrometer/Prometheus counters, and Netflix DGS GraphQL execution with `DataLoader` batching plus max query depth/complexity DoS guards (`finbridge.graphql.max-depth: 8`, `finbridge.graphql.max-complexity: 100`).
- `FinBridgeIntegrationTest` uses **Testcontainers 1.21.4** (`postgres:16-alpine`, `apache/kafka:3.8.0` pinned for KRaft listener compatibility, `redis:7-alpine`). It skips automatically when Docker is unavailable locally and is enforced non-skipped in CI (**57/57 tests expected, 0 skipped, 7/7 K8s manifests valid**).

### 2. Run Full Stack with Docker Compose

```bash
docker compose up --build
```

To simulate a CardService outage and observe graceful degradation (`partial: true`):

```bash
CARD_FAULT_MODE=unavailable docker compose up --build
```

### 3. API Examples

**REST — Account Overview** (requires `SCOPE_banking:read`):

```bash
curl -H "Authorization: Bearer $TOKEN" \
     -H "X-Correlation-Id: demo-001" \
     http://localhost:8080/api/v1/accounts/acc-001/overview
```

**SSE — Real-Time Pix Transfer Events** (requires `SCOPE_banking:read`, strictly scoped to `{id}`, LGPD-masked, backed by a bounded `MutableSharedFlow` with `DROP_OLDEST`):

```bash
curl -N -H "Authorization: Bearer $TOKEN" \
     -H "Accept: text/event-stream" \
     http://localhost:8080/api/v1/accounts/acc-001/events
```

**REST — Idempotent Pix Transfer** (requires `SCOPE_pix:write`):

```bash
curl -X POST http://localhost:8080/api/v1/pix/transfers \
     -H "Authorization: Bearer $TOKEN" \
     -H "Content-Type: application/json" \
     -d '{
       "idempotencyKey": "pix-demo-001",
       "sourceAccountId": "acc-001",
       "destinationKey": "marina@example.com",
       "amountCents": 15000,
       "currency": "BRL"
     }'
```

**REST — Paginated Pix Transfer History** (requires `SCOPE_banking:read`, `limit` in `1..100`, `offset >= 0`, LGPD-masked destinations, RFC 7807 `400` on invalid bounds/account ID):

```bash
curl -H "Authorization: Bearer $TOKEN" \
     "http://localhost:8080/api/v1/accounts/acc-001/pix/transfers?limit=20&offset=0"
```

**GraphQL — Account Overview with DataLoader-batched Cards** (requires `SCOPE_banking:read`):

```graphql
query {
  accountOverview(accountId: "acc-001") {
    accountId
    holderName
    balanceCents
    currency
    cards {
      cardId
      brand
      last4
    }
  }
}
```

**GraphQL — Paginated Pix Transfer History** (requires `SCOPE_banking:read`):

```graphql
query {
  pixTransfers(accountId: "acc-001", limit: 20, offset: 0) {
    limit
    offset
    totalCount
    items {
      id
      maskedDestination
      amountCents
      status
    }
  }
}
```

**Health & Metrics:** `/actuator/health/liveness`, `/actuator/health/readiness`, `/actuator/prometheus`.

Custom Prometheus counters exposed by `BffMetrics`:
- `finbridge_pix_transfers_total{outcome="requested|duplicate|processed|failed"}`
- `finbridge_pix_dlt_total{reason="processing_error|malformed_payload"}`
- `finbridge_bff_cache_total{result="hit|miss|error"}`
- `finbridge_grpc_degraded_total{section="cards"}`
- `finbridge_rate_limit_rejected_total{route="api|graphql"}`

## License

[MIT](LICENSE)
