<div align="center">

# 🍅 Tomato Live

### Real-time food order dispatch and live tracking backend

*The nearest free rider gets the order in seconds. No order goes to two riders. No rider carries more than they can handle. The customer watches the rider move live.*

![Java](https://img.shields.io/badge/Java-21-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.0-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-17-4169E1?style=for-the-badge&logo=postgresql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-8-DC382D?style=for-the-badge&logo=redis&logoColor=white)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?style=for-the-badge&logo=docker&logoColor=white)
![AWS](https://img.shields.io/badge/AWS-EC2-FF9900?style=for-the-badge&logo=amazonaws&logoColor=white)

**[Live API](YOUR_LIVE_URL)** · **[Swagger Docs](YOUR_LIVE_URL/docs)** · **[Architecture](ARCHITECTURE.md)**

*Built solo for AccioJob India AI Open, Round 2.*

</div>

---

## Table of contents

- [The problem](#the-problem)
- [Feature status](#feature-status)
- [Architecture](#architecture)
- [How dispatch stays correct under concurrency](#how-dispatch-stays-correct-under-concurrency)
- [Order lifecycle](#order-lifecycle)
- [Data model](#data-model)
- [API reference](#api-reference)
- [Quick start](#quick-start)
- [Try it in 2 minutes](#try-it-in-2-minutes)
- [Payment webhook](#payment-webhook)
- [Live tracking (SSE)](#live-tracking-sse)
- [Testing](#testing)
- [Project structure](#project-structure)
- [Design decisions and trade-offs](#design-decisions-and-trade-offs)
- [AI usage log](#ai-usage-log)
- [Known limitations](#known-limitations)

---

## The problem

Tomato does around **50,000 orders a day in one city**. When food is ready:

| Requirement | What this backend does |
|---|---|
| Nearest free rider is assigned within seconds | Async dispatch worker, Redis GEO search |
| No order goes to two riders | Database-enforced single live offer per order |
| No rider exceeds capacity | Atomic capacity reservation plus a CHECK constraint |
| Customers see the rider move live, with an ETA | Server-Sent Events, ETA recomputed on each location ping |
| Payments cannot be forged or replayed | HMAC-SHA256 signature, timestamp window, event-id dedupe |
| Support answers must be true | AI answers only from tool calls on real order data |

---

## Feature status

> Honest status. A ✅ means it works on the **live deployment**, not just locally.

| Module | Scope | Status |
|---|---|---|
| **M1** Auth and roles | JWT, 4 roles, validation, one error format | ✅ |
| **M2** Orders | State machine, `Idempotency-Key`, ownership checks | ⬜ update |
| **M3** Rider location | Redis GEO pings, 60 s offline detection | ⬜ update |
| **M4** Dispatch | Queue worker, 30 s offers, race safety | ⬜ update |
| **M5** Live tracking | SSE stream, status events, updating ETA | ⬜ update |
| **M6** Payments | Signed webhook, replay protection | ⬜ update |
| **M7** AI support | Tool-grounded answers, delay classification | ⬜ update |
| **G1** Race tests | Concurrent dispatch integration tests | ⬜ update |
| **G2** Simulator | 200 orders and 100 moving riders | ⬜ update |
| Eval hooks | `/api/eval/actors`, `/api/riders/:id/offers` | ✅ actors / ⬜ offers |
| OpenAPI | `/docs` | ✅ |
| Deployment | AWS EC2, Docker Compose | ✅ |

Legend: ✅ done and verified live · 🟡 partial · ⬜ not done

---

## Architecture

One deployable Spring Boot application split into clear modules. PostgreSQL is the **source of truth**. Redis is used only for speed: rider locations and the dispatch queue.

```mermaid
flowchart LR
    C[Customer app] -->|REST| API
    RS[Restaurant] -->|REST| API
    RD[Rider app] -->|location ping every 5s| API
    PP[Payment provider] -->|signed webhook| API

    subgraph APP[Tomato Live - Spring Boot]
        API[REST API and Security]
        DW[Dispatch worker]
        EX[Offer expiry job]
        SW[Recovery sweeper]
        SSE[SSE gateway]
        AI[AI support tools]
    end

    API --> PG[(PostgreSQL 17<br/>orders, riders, offers,<br/>payments, idempotency)]
    API --> RG[(Redis 8<br/>GEO + last seen)]
    API -->|XADD| ST[(Redis Stream<br/>dispatch jobs)]
    ST --> DW
    DW --> RG
    DW --> PG
    EX --> PG
    SW --> PG
    SW --> ST
    API --> SSE
    SSE -->|live events| C
    AI --> PG
    AI --> RG
```

**Why this split**

- **Dispatch never runs inside an HTTP request.** The READY transition only commits and enqueues a job.
- **Location pings never touch PostgreSQL.** 100 riders pinging every 5 seconds is a Redis write, not a database write.
- **Correctness lives in the database,** not in application-side counting.

---

## How dispatch stays correct under concurrency

This is the heart of the project.

```mermaid
sequenceDiagram
    autonumber
    participant R as Restaurant
    participant A as API
    participant P as PostgreSQL
    participant S as Redis Stream
    participant W as Dispatch worker
    participant G as Redis GEO
    participant D as Rider

    R->>A: status = READY
    A->>P: conditional UPDATE (READY only if ACCEPTED)
    A->>S: enqueue dispatch job
    S->>W: job delivered
    W->>G: GEOSEARCH nearest online riders
    W->>P: atomic reserve (only if free capacity)
    W->>P: INSERT offer, expires in 30 s
    D->>A: accept offer
    A->>P: one transaction: offer to ACCEPTED, order gets rider, reserved minus 1, active plus 1
    A-->>D: assigned
```

| Guarantee | How it is enforced |
|---|---|
| **One rider per order** | Partial unique index `uq_one_live_offer_per_order` allows a single `PENDING` or `ACCEPTED` offer per order, plus `UPDATE orders SET rider_id = ? WHERE rider_id IS NULL` |
| **Rider never over capacity** | `UPDATE riders SET reserved_orders = reserved_orders + 1 WHERE id = ? AND active_orders + reserved_orders < capacity`, backed by the `rider_load_ok` CHECK constraint |
| **Late accept is rejected** | Accept runs `... WHERE status = 'PENDING' AND expires_at > now()`; zero rows updated returns `409` |
| **Expired offers move on** | Expiry job picks expired offers with `FOR UPDATE SKIP LOCKED`, releases the reservation, re-enqueues the order |
| **Lost queue message is recovered** | A sweeper re-enqueues `READY` orders that have no live offer |
| **Duplicate order requests** | Primary key `(customer_id, idem_key)` on `idempotency_keys` |
| **Replayed webhooks** | Primary key `event_id` on `webhook_events` |
| **Offline riders get nothing** | Last-seen older than 60 s is treated as offline |

---

## Order lifecycle

```mermaid
stateDiagram-v2
    [*] --> PLACED
    PLACED --> ACCEPTED: payment confirmed and restaurant accepts
    ACCEPTED --> READY: restaurant marks ready
    READY --> PICKED_UP: assigned rider picks up
    PICKED_UP --> DELIVERED: assigned rider delivers
    PLACED --> CANCELLED
    ACCEPTED --> CANCELLED
    READY --> CANCELLED
    DELIVERED --> [*]
    CANCELLED --> [*]
```

| Transition | Who may do it |
|---|---|
| `ACCEPTED`, `READY` | Restaurant that owns the order |
| `PICKED_UP`, `DELIVERED` | The rider assigned to the order |
| `CANCELLED` | Customer or restaurant before pickup, admin per policy |

Every transition is a conditional update (`WHERE id = ? AND status = ?`), so two simultaneous requests cannot both win, and every change is written to `order_status_history`.

---

## Data model

```mermaid
erDiagram
    USERS ||--o| RESTAURANTS : "is"
    USERS ||--o| RIDERS : "is"
    USERS ||--o{ ORDERS : places
    RESTAURANTS ||--o{ ORDERS : receives
    RIDERS ||--o{ ORDERS : delivers
    ORDERS ||--|{ ORDER_ITEMS : contains
    ORDERS ||--o{ ORDER_STATUS_HISTORY : tracks
    ORDERS ||--o{ DISPATCH_OFFERS : generates
    RIDERS ||--o{ DISPATCH_OFFERS : receives
    ORDERS ||--o{ PAYMENTS : has
    USERS ||--o{ IDEMPOTENCY_KEYS : owns
    IDEMPOTENCY_KEYS }o--|| ORDERS : resolves_to
    WEBHOOK_EVENTS {
        string event_id PK
    }
    RIDERS {
        int capacity
        int active_orders
        int reserved_orders
    }
    DISPATCH_OFFERS {
        string status
        timestamptz expires_at
    }
```

Schema is managed by Flyway (`V1` initial schema, `V2` relaxes the offer-expiry check so late-accept can be tested).

---

## API reference

Full interactive docs: **`/docs`** (OpenAPI JSON at `/v3/api-docs`).

| Method | Endpoint | Role | Purpose |
|---|---|---|---|
| POST | `/api/auth/register` | public | Register |
| POST | `/api/auth/login` | public | Login, returns JWT |
| POST | `/api/orders` | customer | Create order (`Idempotency-Key` header) |
| GET | `/api/orders/{id}` | owner or admin | Order details |
| POST | `/api/orders/{id}/status` | restaurant / rider | Move through the state machine |
| POST | `/api/riders/{id}/location` | rider | Location ping |
| GET | `/api/riders/{id}/offers` | rider | Pending offers |
| POST | `/api/riders/{id}/offers/{offerId}/accept` | rider | Accept an offer |
| GET | `/api/orders/{id}/track` | customer / admin | SSE live tracking |
| POST | `/api/payments/webhook` | signature | Payment events |
| POST | `/api/support/ask` | customer | AI support |
| POST | `/api/eval/actors` | flag | Test actors (needs `EVAL_ENABLED=true`) |
| GET | `/actuator/health` | public | Health |

**Error format (same everywhere):**

```json
{
  "error": { "code": "VALIDATION_ERROR", "message": "Invalid request", "details": {} },
  "timestamp": "2026-12-24T09:00:00Z",
  "path": "/api/orders"
}
```

---

## Quick start

**Prerequisites:** Docker and Docker Compose. (Java 21 and Maven only if you run outside Docker.)

```bash
git clone https://github.com/Md-Kaif-coder/tomato-live.git
cd tomato-live
cp .env.example .env        # then fill in the values below
docker compose up -d --build
curl http://localhost:8080/actuator/health
```

Expected: `{"groups":["liveness","readiness"],"status":"UP"}`

### Environment variables

| Variable | Required | Description |
|---|---|---|
| `DB_PASSWORD` | yes | PostgreSQL password |
| `JWT_SECRET_BASE64` | yes | Base64 secret, at least 32 bytes. Generate: `openssl rand -base64 48` |
| `WEBHOOK_SECRET` | yes | Payment webhook secret. Evaluator value: `whsec_aiopen_r2_test` |
| `EVAL_ENABLED` | no | `true` exposes `/api/eval/actors`. Default `false` |
| `GEMINI_API_KEY` | no | Enables LLM phrasing for support answers. Without it, template answers are used |

Never commit `.env`. Only `.env.example` is in the repo.

---

## Try it in 2 minutes

**1. Create test actors** (needs `EVAL_ENABLED=true`):

```bash
curl -s -X POST http://localhost:8080/api/eval/actors \
  -H "Content-Type: application/json" \
  -d '{"riders":3,"restaurants":1,"customers":1,"near":{"lat":28.6139,"lng":77.2090},"rider_capacity":2}'
```

The response contains each actor's `id` and a ready-to-use JWT `token`.

**2. Use a token:**

```bash
curl -H "Authorization: Bearer <token>" http://localhost:8080/api/orders/<order-id>
```

**3. Check authorization works:** a request without a token returns `401`, and a rider token on a customer-only endpoint returns `403`.

### Test logins

| Role | How to get one |
|---|---|
| Customer / Restaurant / Rider | `POST /api/eval/actors` (returns tokens) or `POST /api/auth/register` |
| Admin | Register with role `ADMIN` or create via the eval endpoint |

---

## Payment webhook

`POST /api/payments/webhook`

```text
X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, "<t>.<raw body>")>
```

- Signature is computed over the **raw bytes** of the body, compared in constant time.
- Timestamps outside the allowed window are rejected (stops replays of old events).
- `event_id` is stored once; a repeated event returns success without changing state.
- The amount must match the order total.
- An order can only be accepted after its payment has succeeded.

**Sign and send a test event:**

```bash
BODY='{"id":"evt_1001","type":"payment.succeeded","data":{"order_id":"<order-id>","amount":499.00}}'
T=$(date +%s)
SIG=$(printf '%s.%s' "$T" "$BODY" | openssl dgst -sha256 -hmac "whsec_aiopen_r2_test" | sed 's/^.* //')

curl -X POST http://localhost:8080/api/payments/webhook \
  -H "Content-Type: application/json" \
  -H "X-Signature: t=$T,v1=$SIG" \
  -d "$BODY"
```

| Case | Result |
|---|---|
| Valid signature | `200`, order marked paid |
| Same event again | `200`, no second payment |
| Wrong signature | `401` |
| Old timestamp | rejected |

---

## Live tracking (SSE)

`GET /api/orders/{id}/track` with `Authorization: Bearer <customer token>`

```bash
curl -N -H "Authorization: Bearer <token>" http://localhost:8080/api/orders/<order-id>/track
```

The stream pushes rider location, status changes and an updated ETA, with a heartbeat every 15 seconds to keep the connection alive.

> ETA is an approximation: haversine distance divided by a configurable average speed. It does not use live traffic.

---

## Testing

```bash
./mvnw clean verify
```

Planned and implemented test areas:

| Area | What is verified |
|---|---|
| Authorization | 401 without token, 403 wrong role, access limited to the owner |
| State machine | Illegal transitions rejected |
| Idempotency | Same key sent in parallel creates exactly one order |
| Dispatch races | Two riders accepting one offer: exactly one wins |
| Capacity | One rider, many ready orders: never above capacity |
| Webhook | Forged and replayed events rejected |
| AI support | Answers come from tool results, never invented |

**Load simulator:** run 100 simulated riders and 300 orders against the live URL, then check the invariants (zero double assignments, zero capacity violations).

| Metric | Result |
|---|---|
| Double assignments | _fill after running the simulator_ |
| Capacity violations | _fill after running the simulator_ |
| Orders dispatched | _fill after running the simulator_ |

---

## Project structure

```text
com.tomato.live
├── auth          registration, login, JWT
├── user          users and roles
├── order         orders, items, state machine, idempotency
├── rider         riders, capacity, location
├── restaurant    restaurant profile
├── dispatch      queue worker, offers, expiry, sweeper
├── tracking      SSE gateway and ETA
├── payment       webhook verification, payments
├── support       AI support tools and delay classification
├── eval          evaluator test actors
├── config        security, JWT, beans
└── common        shared error handling
```

---

## Design decisions and trade-offs

| Decision | Why | Trade-off |
|---|---|---|
| Modular monolith | One deployable, clear boundaries, easy to run for evaluators | Scaling is vertical until modules are split |
| PostgreSQL as source of truth | Transactions and constraints give correctness | Higher latency than pure in-memory |
| Redis only for location and queue | Fast writes at 5 s ping rate | Locations are lost if Redis loses data (riders re-ping within 5 s) |
| Capacity enforced in the database | Race-proof, survives app bugs | Needs reserve and release on every exit path |
| Recovery sweeper instead of an outbox table | Simple, covers crash between commit and enqueue | Small delay before a lost job is retried |
| SSE instead of WebSocket | One-way updates, simple, proxy friendly | Not bidirectional |
| Rule-based delay classification | Deterministic and explainable | Less flexible than a model |
| LLM only phrases the answer | Facts come from tools, so no invented status | Answer style depends on the model |

Deeper write-up and diagrams: **[ARCHITECTURE.md](ARCHITECTURE.md)**.

---

## AI usage log

AI tools were used as assistants. Every design decision was reviewed and is explained in the walkthrough.

| Area | Tool | What it was used for | What I changed or verified |
|---|---|---|---|
| Project setup | ChatGPT, Claude | Docker, Compose and Spring configuration | Ran every step locally, fixed the timezone and Docker build issues |
| Schema design | ChatGPT, Claude | Initial schema review | Added capacity reservation, partial unique index, removed a constraint that blocked late-accept tests |
| _add more rows as you build_ | | | |

---

## Known limitations

- ETA is distance based, not traffic aware.
- Single-node deployment; SSE connections are held in memory.
- Pricing, menus and restaurant discovery are out of scope.

---

<div align="center">

**Built by [Md Kaif](https://github.com/Md-Kaif-coder)**

*Java · Spring Boot · PostgreSQL · Redis · Docker · AWS*

</div>
