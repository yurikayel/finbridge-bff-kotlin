# Security Policy

## Scope

This repository implements a fictional banking BFF demonstration (`FinBridge`). Do not submit real customer data, production credentials, or live banking identifiers to any environment running this code.

## Authentication & Authorization

- **Fail-closed resource server:** All business endpoints require a valid Bearer JWT verified via either `OAUTH2_JWK_SET_URI` (RS256/JWKS, recommended in production) or `JWT_HS256_SECRET` (>= 32 bytes for local development and tests). Startup fails fast if neither is configured.
- **Least-privilege scopes:**
  - `GET /api/v1/accounts/**` and GraphQL `accountOverview`: `SCOPE_banking:read`
  - `POST /api/v1/pix/transfers` and GraphQL `requestPixTransfer`: `SCOPE_pix:write`
  - Unmatched routes are explicitly denied (`anyExchange().denyAll()`).
- **Edge controls (`apigee/apiproxy/`):** Enforces `VerifyJWT` (RS256/JWKS), `SpikeArrest`, per-subject `Quota`, `X-Correlation-Id` propagation, and RFC 7807 Problem JSON error responses.
- **Kubernetes hardening (`k8s/`):** Runs as non-root UID `10001` with `readOnlyRootFilesystem: true`, dropped Linux capabilities, `RuntimeDefault` seccomp profile, `automountServiceAccountToken: false`, and explicit ingress/egress `NetworkPolicy`.

## Actuator & Operational Endpoint Isolation

- `/actuator/prometheus`, `/actuator/health/**`, and `/actuator/info` are permitted without JWT in `SecurityConfig` and bypassed in `RateLimitWebFilter` solely for in-cluster Kubernetes liveness/readiness probes (`k8s/deployment.yaml`) and internal Prometheus scraping.
- **Cluster-internal only:** `/actuator/prometheus` and `/actuator/health/**` (and all other `/actuator/**` endpoints) are **cluster-internal only** (`NetworkPolicy`-protected in `k8s/networkpolicy.yaml`) and **MUST NEVER** be routed, proxied, or exempted through external Apigee (`apigee/apiproxy/`) or public Ingress proxies.
- The CI `apigee-and-k8s` job enforces an offline assertion failing if any file under `apigee/apiproxy/` routes or references `/actuator`.
- In `k8s/networkpolicy.yaml`, ingress on TCP `8080` is restricted to the `ingress-gateway` namespace; public Ingress rules must only forward API/GraphQL routes (never `/actuator/**`), and in-cluster scraping should remain isolated to internal cluster traffic.

## LGPD Data Minimization

`LgpdMasker` masks sensitive identifiers before logging or returning transfer summaries:
- CPF: `***.456.789-**`
- Account number: last 3 characters visible (`*****8-4`)
- Pix keys: emails (`ma***@example.com`), CPFs, and opaque keys (`ab***yz`)

API error responses use RFC 7807 `ProblemDetail` payloads with `X-Correlation-Id` and never leak stack traces or raw upstream error details.

## Reporting Issues

For security findings in this repository, open a private security advisory on GitHub instead of a public issue.
