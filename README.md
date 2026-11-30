# FD Orchestration Platform

A customer-facing **Deposit Service** that books fixed deposits through a downstream bank,
and the **Fake Bank** simulator it talks to.

The interesting part is not the happy path. It is what happens when the bank accepts a
deposit and then fails to answer in time — and how the service guarantees the customer
never ends up with two fixed deposits holding their money, **without storing a single row
of its own**.

```
fd-orchestration-platform
├── fd-orchestrator-service   the Deposit Service   
└── fd-bank-simulator         the Fake Bank         
```

---

## Table of contents

1. [Quick start](#1-quick-start)
2. [Architecture](#2-architecture)
3. [Why the service is stateless](#3-why-the-service-is-stateless)
4. [Transaction reference generation](#4-transaction-reference-generation)
5. [Request lifecycle: status first, create second](#5-request-lifecycle-status-first-create-second)
6. [Timeout recovery](#6-timeout-recovery)
7. [Duplicate prevention and concurrency](#7-duplicate-prevention-and-concurrency)
8. [API documentation](#8-api-documentation)
9. [Configuration](#9-configuration)
10. [Circuit breaker](#10-circuit-breaker)
11. [Retry policy](#11-retry-policy)

---

## 1. Quick start

### Prerequisites

| Requirement | Notes |
|---|---|
| **JDK 17 or newer on `PATH`** | Needed to *run Gradle itself* — the Spring Boot Gradle plugin refuses to load on an older JVM. |
| Java 21 toolchain | **Downloaded automatically.** `settings.gradle.kts` applies the foojay toolchain resolver, so you do not need to install JDK 21 by hand. |
| Internet access on first build | For Gradle, the toolchain and dependencies. |

> If `java -version` reports 11 or 8, install any JDK 17+ and point `JAVA_HOME` at it.
> The project still *compiles and runs* on Java 21 — Gradle just needs a modern JVM to boot.

### Build and test

```bash
# macOS / Linux / GitHub Codespaces
./gradlew build            # compiles + runs unit and integration tests
./gradlew e2eTest          # end-to-end tests against the real Fake Bank
./gradlew check            # everything

# Windows
gradlew.bat build
gradlew.bat e2eTest
```

### Run both services

The portable way — two terminals, no scripts:

```bash
./gradlew :fd-bank-simulator:bootRun        # terminal 1, port 8081
./gradlew :fd-orchestrator-service:bootRun  # terminal 2, port 8080
```

Or use the helper scripts, which build, start, and wait for health:

```bash
./scripts/start-all.sh          # macOS / Linux / Codespaces
./scripts/smoke-test.sh         # walks all 11 scenarios with curl
./scripts/stop-all.sh
```

```powershell
.\scripts\start-all.ps1         # Windows
.\scripts\smoke-test.ps1
.\scripts\stop-all.ps1
```

**Ports already taken?** Both scripts accept overrides, and you will be warned if
something is already listening:

```bash
BANK_PORT=18081 APP_PORT=18080 ./scripts/start-all.sh
APP_PORT=18080 ./scripts/smoke-test.sh
```

```powershell
.\scripts\start-all.ps1 -BankPort 18081 -AppPort 18080
```

> **A note on `localhost`.** Everything in this repo addresses `127.0.0.1` explicitly
> rather than `localhost`. On a machine where a proxy (mitmproxy, Fiddler, a corporate
> agent) binds the IPv4 loopback while a JVM binds the IPv6 wildcard, `localhost` and
> `127.0.0.1` reach *different processes* — and the symptom is a baffling `404` or `502`
> from a service you can curl successfully. This bit during development; see
> [§14](#14-assumptions-and-limitations).

### Where things live

| | URL |
|---|---|
| Deposit Service | <http://127.0.0.1:8080> |
| Deposit Service API docs | <http://127.0.0.1:8080/swagger-ui.html> |
| Deposit Service health | <http://127.0.0.1:8080/actuator/health> |
| Circuit breaker state | <http://127.0.0.1:8080/actuator/circuitbreakers> |
| Fake Bank | <http://127.0.0.1:8081> |
| Fake Bank API docs | <http://127.0.0.1:8081/swagger-ui.html> |

---

## 2. Architecture

```mermaid
flowchart LR
    Customer([Customer])

    subgraph DS["fd-orchestrator-service  (stateless)"]
        direction TB
        C["DepositController<br/><i>validate, map HTTP status</i>"]
        GEH["GlobalExceptionHandler<br/><i>one error shape</i>"]
        S["DepositService<br/><i>status-first / create-second</i>"]
        REF["TransactionReferenceGenerator<br/><i>ref = f(clientId, idempotencyKey)</i>"]
        CB(["Resilience4j<br/>circuit breaker"])
        BC["BankConnector<br/><i>the only HTTP caller</i>"]
        XT["BankExceptionTranslator<br/><i>was the outcome certain?</i>"]
        MASK["AccountMasker"]
    end

    subgraph BANK["fd-bank-simulator  (untouched)"]
        direction TB
        BAPI["POST /fake-bank/fd<br/>GET /fake-bank/transactions/{ref}"]
        STORE[("ConcurrentHashMap<br/><i>source of truth</i>")]
    end

    Customer -->|"POST /v1/deposits<br/>Idempotency-Key, X-Client-Id"| C
    C --> S
    S --> REF
    S --> CB
    CB --> BC
    BC -->|Spring RestClient over HTTP| BAPI
    BAPI --- STORE
    BC --> XT
    S --> MASK
    C -.-> GEH
```

### Design rules this layout enforces

| Rule | Where it is enforced |
|---|---|
| Only one class speaks HTTP to the bank | `BankConnector` |
| Public and bank DTOs never mix | `api/dto/*` vs `bank/dto/*` |
| The service owns no state | no repository, no cache, no map — nothing to own |
| A create is issued at most once | `BankConnector.createFixedDeposit` + `NeverRetryStrategy` |
| Account numbers leave only masked | `AccountMasker`, applied in `DepositService` |
| Every failure looks the same to a caller | `GlobalExceptionHandler` |

### Package layout

```
com.fdplatform.orchestrator
├── api/                  DepositController, GlobalExceptionHandler, dto/
├── bank/                 BankConnector, BankExceptionTranslator, BankLookupResult,
│                         BankOperation, dto/, exception/
├── config/               BankClientProperties, BankRestClientConfig,
│                         CircuitBreakerConfiguration, NeverRetryStrategy
├── service/              DepositService, DepositCommand, DepositOutcome,
│                         TransactionReferenceGenerator, exception/
└── support/              AccountMasker, CorrelationIdFilter
```

---

## 3. Why the service is stateless

The service has **no database, no cache, no in-memory transaction map**. That is not a
shortcut — it is the design.

A service that remembers its own deposits has to keep that memory consistent with the
bank. The moment the two disagree — a crash between "bank said yes" and "we wrote it
down", a failed write, a stale replica — the service starts lying to customers about
money. You then need distributed transactions, or an outbox, or reconciliation, to repair
a problem you created by keeping a second copy of the truth.

Instead:

> **The bank is the single source of truth. The service's only job is to ask it the right
> question, and the deterministic transaction reference is what makes the right question
> askable.**

What this buys:

- **Horizontal scale for free.** Any instance can serve any retry. No sticky sessions, no
  shared cache, no leader.
- **Crash safety.** An instance can die mid-request and lose nothing, because it was
  holding nothing. The next request reconstructs everything it needs from the headers.
- **No reconciliation job.** There is no second ledger to drift.
- **Trivial deploys.** Rolling restarts cannot strand in-flight idempotency state.

What it costs — stated honestly in [§14](#14-assumptions-and-limitations):

- Every request costs one extra HTTP round trip (the status read).
- The service cannot detect that a retry carried a *different* payload, because it never
  stored the first one.
- Idempotency lives exactly as long as the bank keeps the record.

---

## 4. Transaction reference generation

```java
seed = clientId + '' + idempotencyKey
ref  = "FD" + UUID.nameUUIDFromBytes(seed.getBytes(UTF_8))
                 .toString().replace("-", "")
                 .substring(0, 18)
```

20 characters: `FD` + 18 lowercase hex. For example

```
X-Client-Id:     retail-app
Idempotency-Key: key-success-0001
    ->           FD6e37f91a3eb73bd192
```

Four decisions worth defending:

**`UUID.nameUUIDFromBytes` (a type-3, MD5-based name UUID).** It is a *pure function*:
same inputs, same output, on every instance, in every JVM, forever. That property — not
cryptographic strength — is what idempotency needs. It is being used as a fast, stable
content hash, not as a security primitive.

**Scoped by `X-Client-Id`.** Two tenants can both send `Idempotency-Key: 12345` without
colliding. If the key alone seeded the reference, one client could — by accident or
design — collide with another client's deposit, and the second one would silently receive
the first one's result.

**Joined with `0x1F` (ASCII Unit Separator).** A printable separator would let
`("ab", "c")` and `("a", "bc")` produce the same seed. `0x1F` cannot appear inside an HTTP
header value, so the encoding is unambiguous. This is tested explicitly.

**The request body is deliberately *not* part of the seed.** An idempotency key identifies
an *attempt*, not a payload. If the body were included, a retry that differed by a single
whitespace character would generate a new reference and book a **second fixed deposit** —
the exact failure this whole design exists to prevent. The trade-off is covered in
[§14](#14-assumptions-and-limitations).

---

## 5. Request lifecycle: status first, create second

Every single attempt — first try or tenth retry — begins by asking the bank what it
already knows.

```mermaid
flowchart TD
    A["POST /v1/deposits"] --> B{"headers +<br/>body valid?"}
    B -->|no| B1["400<br/>VALIDATION_ERROR /<br/>MISSING_HEADER"]
    B -->|yes| C["ref = f(clientId, idempotencyKey)"]
    C --> D{"circuit breaker<br/>closed?"}
    D -->|open| D1["503 CIRCUIT_OPEN<br/><i>bank never contacted</i>"]
    D -->|closed| E["GET /fake-bank/transactions/{ref}"]

    E -->|"200"| F{"bank status"}
    F -->|SUCCESS| F1["200 SUCCESS<br/><i>replayed, nothing created</i>"]
    F -->|FAILED| F2["200 FAILED<br/>+ failureReason"]

    E -->|"404"| G["POST /fake-bank/fd<br/><b>exactly once, never retried</b>"]
    E -->|"503 / unreachable"| E1["503 BANK_UNAVAILABLE"]
    E -->|"timeout"| E2["504 BANK_TIMEOUT<br/><i>no blind create</i>"]

    G -->|"200 SUCCESS"| G1["201 CREATED<br/>+ Location"]
    G -->|"200 FAILED"| G2["200 FAILED"]
    G -->|"409 DUPLICATE"| H["re-read status"]
    G -->|"503 / refused"| G3["503 BANK_UNAVAILABLE<br/><i>outcome certain: not created</i>"]
    G -->|"timeout / garbage"| G4["202 PENDING<br/><i>outcome unknown</i>"]

    H -->|found| H1["200 — the winner's result"]
    H -->|"not found / error"| G4
```

The branch that matters most is the bottom right. When the create's outcome is
**uncertain**, the answer is `202 PENDING` — never `FAILED`, and never an automatic retry.

### HTTP status codes

| Situation | Status | Body |
|---|---|---|
| Deposit created by *this* call | `201 Created` | `status: SUCCESS` + `Location` |
| Deposit already existed (replay) | `200 OK` | `status: SUCCESS` |
| Bank rejected it for a business reason | `200 OK` | `status: FAILED` + `failureReason` |
| Outcome not yet known | `202 Accepted` | `status: PENDING` |
| Validation / missing header | `400 Bad Request` | `code: VALIDATION_ERROR` \| `MISSING_HEADER` |
| Unknown reference (GET) | `404 Not Found` | `code: TRANSACTION_NOT_FOUND` |
| Bank down, nothing created | `503` | `code: BANK_UNAVAILABLE` |
| Breaker open | `503` | `code: CIRCUIT_OPEN` |
| Status read timed out (GET) | `504` | `code: BANK_TIMEOUT` |
| Bank spoke nonsense | `502` | `code: BANK_PROTOCOL_ERROR` |

`201` vs `200` is deliberate: a client can tell whether *it* created the deposit or merely
rediscovered one. A business rejection is `200`, not `4xx`, because the request was
processed perfectly — the *answer* was no, and `GET` returns that same body.

---

## 6. Timeout recovery

The scenario the whole design is built around. Amount `999` makes the Fake Bank **record
the deposit and then sleep 5 seconds**. Our read timeout is 2 seconds.

```mermaid
sequenceDiagram
    autonumber
    participant C as Customer
    participant D as Deposit Service
    participant B as Fake Bank

    rect rgb(255, 243, 224)
    note over C,B: Attempt 1 — the bank succeeds but cannot say so in time
    C->>D: POST /v1/deposits (Idempotency-Key: K, amount 999)
    D->>D: ref = f(clientId, K) = FD…
    D->>B: GET /fake-bank/transactions/FD…
    B-->>D: 404 NOT_FOUND
    D->>B: POST /fake-bank/fd  (ref FD…)
    activate B
    B->>B: records SUCCESS, FD account allocated
    B->>B: sleeps 5s
    note right of D: read timeout fires at 2s.<br/>NO retry. NO second status read.
    D--xB: read timeout
    deactivate B
    D-->>C: 202 PENDING — "retry the same request"
    end

    rect rgb(232, 245, 233)
    note over C,B: Attempt 2 — identical request, same Idempotency-Key
    C->>D: POST /v1/deposits (Idempotency-Key: K, amount 999)
    D->>D: ref = f(clientId, K) = FD… (same reference)
    D->>B: GET /fake-bank/transactions/FD…
    B-->>D: 200 SUCCESS, fdAccountNumber FD1236
    note right of D: found — so no create is issued
    D-->>C: 200 SUCCESS, maskedFdAccountNumber ****1236
    end
```

Three things are load-bearing here.

**The create is not retried.** The bank may already hold the deposit. Retrying would book
a second one with real money in it.

**`PENDING` is not re-resolved inside the same request.** It would be tempting to do one
more status read right after the timeout. We deliberately do not: with the Fake Bank that
read would race its own slow write, and the service would report `SUCCESS` or `NOT_FOUND`
essentially at random. Returning `PENDING` and letting the *next* request resolve it is
both honest and deterministic. This is asserted by
`DepositServiceTest > pendingDoesNotImmediatelyReResolve`.

**`PENDING` is never `FAILED`.** Telling a customer their deposit failed when it may have
succeeded is an invitation to create a duplicate.

Measured on a live run: the caller is released at **2s**, not 5s, and the retry returns the
same `transactionRef` with a real FD account number.

---

## 7. Duplicate prevention and concurrency

The service takes **no locks** and keeps **no state**, so two simultaneous identical
requests genuinely can both pass the status check. That is fine, because correctness does
not depend on them being serialised:

```mermaid
sequenceDiagram
    participant A as Caller A
    participant B as Caller B
    participant S as Deposit Service
    participant K as Fake Bank

    par identical requests, same Idempotency-Key
        A->>S: POST /v1/deposits
        S->>K: GET status FD… → 404
    and
        B->>S: POST /v1/deposits
        S->>K: GET status FD… → 404
    end

    S->>K: POST /fake-bank/fd (A)
    K-->>S: 200 SUCCESS, FD1234
    S-->>A: 201 Created, ****1234

    S->>K: POST /fake-bank/fd (B)
    K-->>S: 409 DUPLICATE_TRANSACTION
    note over S: not a failure — proof that no<br/>second deposit was created
    S->>K: GET status FD…
    K-->>S: 200 SUCCESS, FD1234
    S-->>B: 200 OK, ****1234
```

The bank's `putIfAbsent` is the serialisation point. The loser's `409` is treated as a
**positive signal** — it proves the duplicate guard worked — and is resolved with one
status read. It is deliberately *not* a `BankTechnicalException` and never counts towards
the circuit breaker.

Verified end-to-end against the real bank: **16 simultaneous identical requests produce
exactly one `201`, fifteen `200`s, and a single shared FD account number**
(`ConcurrentDuplicateE2ETest`).

---

## 8. API documentation

### `POST /v1/deposits`

**Headers**

| Header | Required | Rules |
|---|---|---|
| `Idempotency-Key` | **yes** | 8–128 characters |
| `X-Client-Id` | **yes** | 3–64 characters |
| `Content-Type` | yes | `application/json` |
| `X-Correlation-Id` | no | echoed back; generated if absent |

**Body**

| Field | Rules |
|---|---|
| `customerRef` | 3–64 chars, `[A-Za-z0-9._-]` |
| `sourceAccount` | 9–18 digits |
| `amount` | 1 – 10,000,000 |
| `tenureMonths` | 6 – 120 |

```bash
curl -i -X POST "http://127.0.0.1:8080/v1/deposits" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: 2f1c9a74-0f0a-4f4e-9f0c-7a2b3c4d5e6f" \
  -H "X-Client-Id: retail-app" \
  -d '{
    "customerRef": "CUST-1001",
    "sourceAccount": "501234567890",
    "amount": 25000,
    "tenureMonths": 12
  }'
```

```http
HTTP/1.1 201 Created
Location: /v1/deposits/FD6e37f91a3eb73bd192
X-Transaction-Ref: FD6e37f91a3eb73bd192
X-Correlation-Id: 7b1c…

{
  "transactionRef": "FD6e37f91a3eb73bd192",
  "status": "SUCCESS",
  "maskedSourceAccount": "****7890",
  "maskedFdAccountNumber": "****1235",
  "amount": 25000,
  "tenureMonths": 12,
  "message": "Fixed deposit created successfully."
}
```

**Run the exact same command again** — same key, same body:

```http
HTTP/1.1 200 OK

{
  "transactionRef": "FD6e37f91a3eb73bd192",
  "status": "SUCCESS",
  "maskedFdAccountNumber": "****1235",
  "message": "Fixed deposit already exists for this Idempotency-Key; returning the recorded result."
}
```

Same reference, same FD account, `200` instead of `201`, **no second deposit**.

<details>
<summary><b>Other outcomes (click to expand)</b></summary>

**Business rejection — amount 13**

```bash
curl -s -X POST "http://127.0.0.1:8080/v1/deposits" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: demo-business-failure-01" \
  -H "X-Client-Id: retail-app" \
  -d '{"customerRef":"CUST-1001","sourceAccount":"501234567890","amount":13,"tenureMonths":12}'
```
```json
HTTP 200
{ "transactionRef":"FD17edb355ed3c3fc7a3", "status":"FAILED",
  "failureReason":"INSUFFICIENT_FUNDS", "message":"The bank rejected this deposit." }
```

**Slow bank — amount 999 (returns at the 2s read timeout)**

```bash
curl -s -X POST "http://127.0.0.1:8080/v1/deposits" \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: demo-pending-999-0001" \
  -H "X-Client-Id: retail-app" \
  -d '{"customerRef":"CUST-1001","sourceAccount":"501234567890","amount":999,"tenureMonths":12}'
```
```json
HTTP 202
{ "transactionRef":"FDf792c7667136348db4", "status":"PENDING",
  "message":"The bank has not confirmed this deposit yet. Retry the identical request with
             the same Idempotency-Key to obtain the final result; no duplicate deposit will be created." }
```

Repeat it and you get `HTTP 200` with `"status":"SUCCESS"` and `"maskedFdAccountNumber":"****1236"`.

**Bank down — amount 500**

```json
HTTP 503
{ "code":"BANK_UNAVAILABLE",
  "message":"The bank is temporarily unavailable and the deposit was not created. Retry with the same Idempotency-Key." }
```

**Invalid tenure**

```json
HTTP 400
{ "code":"VALIDATION_ERROR", "message":"Request validation failed.",
  "details":[{"field":"tenureMonths","message":"tenureMonths must be between 6 and 120"}] }
```

**Missing `Idempotency-Key`**

```json
HTTP 400
{ "code":"MISSING_HEADER", "message":"Mandatory header 'Idempotency-Key' is missing.",
  "details":[{"field":"Idempotency-Key","message":"header is required"}] }
```

</details>

### `GET /v1/deposits/{transactionRef}`

Reads the authoritative result straight from the bank — the service keeps no copy.

```bash
curl -s "http://127.0.0.1:8080/v1/deposits/FD6e37f91a3eb73bd192"
```
```json
HTTP 200
{ "transactionRef":"FD6e37f91a3eb73bd192", "status":"SUCCESS",
  "maskedFdAccountNumber":"****1235", "message":"Fixed deposit created successfully." }
```

`amount`, `tenureMonths` and `maskedSourceAccount` are absent here, and that is the
statelessness showing through honestly: the service never stored the original request, so
it does not invent them.

```bash
curl -s "http://127.0.0.1:8080/v1/deposits/FD0000000000000000ff"
```
```json
HTTP 404
{ "code":"TRANSACTION_NOT_FOUND",
  "message":"No deposit exists for the supplied transaction reference.",
  "transactionRef":"FD0000000000000000ff" }
```

### Error shape

Every failure, from every endpoint, returns the same object:

```json
{
  "code": "STABLE_MACHINE_READABLE_CODE",
  "message": "A sentence written by this service.",
  "transactionRef": "FD… (when known)",
  "details": [ { "field": "…", "message": "…" } ],
  "timestamp": "2026-11-30T05:16:18.434Z"
}
```

`message` is **always** authored here — never an exception's message, never forwarded from
the bank.

---

## 9. Configuration

All of it is externalised; the values below are the defaults.

```yaml
fdplatform:
  bank:
    base-url:                  ${BANK_BASE_URL:http://localhost:8081}
    connect-timeout:           ${BANK_CONNECT_TIMEOUT:1s}
    read-timeout:              ${BANK_READ_TIMEOUT:2s}       # required default
    status-read-max-retries:   ${BANK_STATUS_READ_MAX_RETRIES:1}
    status-read-retry-backoff: ${BANK_STATUS_READ_RETRY_BACKOFF:100ms}
    max-connections-total:     ${BANK_MAX_CONNECTIONS_TOTAL:100}
    max-connections-per-route: ${BANK_MAX_CONNECTIONS_PER_ROUTE:50}
```

Override per environment however you like:

```bash
BANK_READ_TIMEOUT=3s BANK_BASE_URL=http://bank.internal:8081 \
  java -jar fd-orchestrator-service/build/libs/fd-orchestrator-service-1.0.0-SNAPSHOT.jar
```

`BankClientProperties` is a validated `@ConfigurationProperties` record, so a nonsensical
value fails **at startup** rather than at 3 a.m. on the first bank hiccup.

### Why Apache HttpClient 5 rather than the JDK client

Two correctness reasons, not performance ones:

1. It reports "could not connect" (`ConnectTimeoutException`, `HttpHostConnectException`)
   and "connected but no answer" (`SocketTimeoutException`) as **different exception
   types**. That distinction is exactly what decides between `BANK_UNAVAILABLE` (certain:
   nothing happened) and `PENDING` (unknown). The JDK client blurs them.
2. Its automatic retries can be switched off — see [§11](#11-retry-policy).

---

## 10. Circuit breaker

```yaml
resilience4j.circuitbreaker.instances.bankClient:
  sliding-window-type: COUNT_BASED
  sliding-window-size: 5
  minimum-number-of-calls: 5
  failure-rate-threshold: 100          # 5 of 5 == "five consecutive"
  wait-duration-in-open-state: 30s
  permitted-number-of-calls-in-half-open-state: 1
  record-exceptions:
    - BankTechnicalException
    - DepositPendingException
  ignore-exceptions:
    - BankDuplicateTransactionException
    - DepositNotFoundException
```

**"Five consecutive" in Resilience4j terms.** There is no native consecutive-failure
strategy. A count-based window of 5 with a 100% threshold is the idiomatic expression: a
single success inside the window drops the rate to 80% and the breaker stays closed.

**The breaker wraps the whole orchestration, not each HTTP call.** This matters more than
it looks. Every failing deposit performs a *successful* 404 status read before its failing
create. Had the breaker been wired per HTTP call, the window would have filled with
alternating success/failure and would **never** have reached 100%. Wrapping one customer
request as one sample makes "five consecutive technical failures" mean what an operator
expects. It also forces explicit decoration (`CircuitBreaker.decorateSupplier`) rather
than `@CircuitBreaker`, which would silently do nothing on a self-invoked private method.

**Only technical failures count.** A business rejection and an unknown reference are
*ignored exceptions* — they do not move the breaker at all. Otherwise a handful of
customers with insufficient funds could take the deposit service offline.

**A repeated `PENDING` does count.** A bank that never answers in time is a sick bank, even
though each individual customer received a polite `202`. This is why
`DepositPendingException` is an exception rather than a return value: it is thrown inside
the guarded section so the breaker sees it, then caught immediately outside and turned
into the `202`.

Observed live:

```
req#1..#5  HTTP 503  BANK_UNAVAILABLE
req#6      HTTP 503  CIRCUIT_OPEN         <- bank never contacted

GET /actuator/circuitbreakers
{"bankClient":{"failureRate":"100.0%","bufferedCalls":5,"failedCalls":5,"state":"OPEN"}}
```

---

## 11. Retry policy

The asymmetry is the whole point.

| | Status read (`GET`) | Create (`POST`) |
|---|---|---|
| Safe to repeat | yes | **no** |
| Service-level retry | once, transport failures only | **never** |
| HTTP-client retry | disabled | disabled |
| On `503` | not retried (a deliberate answer) | not retried |
| On `404` | not retried (a normal answer) | n/a |

A create is issued **exactly once**, and that is enforced in two independent places:

```java
HttpClients.custom()
    .disableAutomaticRetries()                      // removes the retry stage
    .setRetryStrategy(NeverRetryStrategy.INSTANCE)  // and says so explicitly
```

Belt and braces deliberately. Apache HttpClient's default strategy replays idempotent
requests on I/O errors **and retries HTTP 429/503** — leaving that on would double-POST a
create behind our back. `NeverRetryStrategy` states the guarantee in code so it survives
anyone later reconfiguring the client.

> This is not hypothetical. During development, `TestRestTemplate` — which auto-detects
> Apache HttpClient 5 — was silently retrying our own `503` responses, running the whole
> orchestration twice and quietly invalidating every "called exactly once" assertion. The
> test harness now pins a no-retry client too. See
> [§13](#13-testing-strategy-and-coverage).

Status reads retry once on **transport-level** failures only (`isTransportLevel() &&
operation.isSafeToRepeat()`). An HTTP answer — `503`, `404` — is the bank having made up
its mind; repeating it would only add load.

---