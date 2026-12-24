<div align="center">

# 🍅 Tomato Live

### Real-Time Food Order Dispatch & Live Tracking Backend

**From restaurant-ready to rider-assigned — reliably, asynchronously, and without double bookings.**

[![Java](https://img.shields.io/badge/Java-21-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white)](https://www.oracle.com/java/)
[![Spring Boot](https://img.shields.io/badge/Spring_Boot-4-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-17-4169E1?style=for-the-badge&logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![Redis](https://img.shields.io/badge/Redis-8-DC382D?style=for-the-badge&logo=redis&logoColor=white)](https://redis.io/)
[![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?style=for-the-badge&logo=docker&logoColor=white)](https://www.docker.com/)
[![AWS](https://img.shields.io/badge/AWS-EC2-FF9900?style=for-the-badge&logo=amazonaws&logoColor=white)](https://aws.amazon.com/ec2/)

**[Live API](YOUR_LIVE_URL)** · **[GitHub Repository](https://github.com/Md-Kaif-coder/tomato-live)** · **[Swagger UI](#-api-reference)** · **[Quick Start](#-quick-start)**

*Built for AccioJob India AI Open — Round 2, Backend Software Engineer Build.*

</div>

---

## 📌 Table of Contents

- [Overview](#-overview)
- [What the System Delivers](#-what-the-system-delivers)
- [Feature Modules and Status](#-feature-modules-and-status)
- [Architecture](#-architecture)
- [Dispatch Reliability & Concurrency](#-dispatch-reliability--concurrency)
- [Order Lifecycle](#-order-lifecycle)
- [Technology Stack](#-technology-stack)
- [API Reference](#-api-reference)
- [Quick Start](#-quick-start)
- [Configuration](#-configuration)
- [Try the Evaluator Flow](#-try-the-evaluator-flow)
- [Test Logins](#-test-logins)
- [Payment Webhook Security](#-payment-webhook-security)
- [Live Order Tracking](#-live-order-tracking)
- [Testing & Verification](#-testing--verification)
- [Project Structure](#-project-structure)
- [Engineering Decisions](#-engineering-decisions)
- [Known Trade-offs](#-known-trade-offs)
- [AI Usage Log](#-ai-usage-log)

---

## 🎯 Overview

Tomato Live is a backend system for a high-throughput, single-city food-delivery platform handling a target scale of **50,000 orders per day**.

The core engineering challenge is not simply creating an order. It is coordinating restaurants, customers, riders, payments, and live tracking while multiple requests and background workers may act on the same data at the same time.

Tomato Live is designed around a few non-negotiable invariants:

- An order must not be assigned to multiple riders.
- A rider must never be assigned beyond their delivery capacity.
- A timed-out or abandoned offer must release its reservation.
- Retried requests and repeated payment webhooks must not create duplicate effects.
- Customers should receive tracking updates based on persisted order and rider data.

The application is implemented as a **modular monolith**. PostgreSQL is the system of record; Redis supports fast location lookups and asynchronous dispatch delivery.

## ⚡ What the System Delivers

| Challenge | Implementation |
|---|---|
| Create orders safely under client retries | `Idempotency-Key` support backed by PostgreSQL |
| Dispatch without blocking the order-status API | Transactional dispatch outbox and Redis Stream worker |
| Find nearby available riders | Redis GEO location search with last-seen filtering |
| Prevent duplicate assignments | Database locking, guarded updates, and offer constraints |
| Enforce rider capacity | Atomic reservation and release operations |
| Recover from expired or missed dispatch attempts | Offer-expiry processing and READY-order recovery |
| Process payment notifications safely | HMAC-SHA256 verification, timestamp validation, and event deduplication |
| Stream order progress | Server-Sent Events (SSE) |
| Answer order-related support questions | Tool-grounded support workflow and delay classification |

---

## 🧩 Feature Modules and Status

| Module | Responsibility | Implementation | Implemented | Live verified |
|---|---|---|:---:|:---:|
| **M1 — Authentication** | Registration, login, JWT authentication, role-based access | Spring Security | ✅ | ⬜ |
| **M2 — Order Management** | Order creation, idempotency, status lifecycle, ownership checks | Spring Boot + PostgreSQL | ✅ | ⬜ |
| **M3 — Rider Location** | Rider location ingestion and fast geo lookup | PostgreSQL + Redis GEO | ✅ | ⬜ |
| **M4 — Dispatch Engine** | Asynchronous dispatch, rider offers, capacity reservation, retries | Redis Streams + PostgreSQL | ✅ | ⬜ |
| **M5 — Live Tracking** | Tracking snapshots, status/location events, ETA support, SSE | Spring events + SSE | ✅ | ⬜ |
| **M6 — Payment Processing** | Signed webhook verification and idempotent payment processing | HMAC-SHA256 + PostgreSQL | ✅ | ⬜ |
| **M7 — Customer Support** | Support tools, order-context retrieval, delay classification | Spring services + optional Gemini integration | ✅ | ⬜ |
| **G1 — Race tests** | Concurrent dispatch integration tests | JUnit + Spring Boot Test | ✅ | n/a |
| **G2 — Simulator** | 100 riders, 300 orders dispatch simulation | Load script | ✅ | ⬜ |

> **Implemented** means the feature is coded and passes automated tests. **Live verified** means it was exercised against the public deployment of the latest commit.

---

## 🏗️ Architecture

Tomato Live uses a **modular monolith**: one Spring Boot application with clear domain boundaries and a separately scheduled/consumed background dispatch workflow.

```mermaid
flowchart LR
    C[Customer] --> API[Spring Boot REST API]
    R[Restaurant] --> API
    D[Rider App] --> API
    P[Payment Provider] -->|Signed webhook| API

    subgraph APP[Tomato Live Application]
        API --> SEC[JWT & Role Security]
        API --> ORD[Order Management]
        API --> LOC[Rider Location]
        API --> TRK[Tracking & SSE]
        API --> SUP[AI Support]
        ORD --> OUT[Transactional Outbox]
        OUT --> PUB[Outbox Publisher]
        PUB --> STREAM[Redis Stream]
        STREAM --> WORK[Dispatch Worker]
        WORK --> OFFER[Offer & Capacity Management]
        JOBS[Expiry & Recovery Schedulers] --> OFFER
    end

    ORD --> PG[(PostgreSQL)]
    LOC --> PG
    LOC --> GEO[(Redis GEO)]
    TRK --> PG
    TRK --> GEO
    OFFER --> PG
    SUP --> PG
    SUP --> GEO
    STREAM --> WORK
    TRK -->|SSE events| C
```

### Data ownership

- **PostgreSQL — source of truth:** users, orders, order items, rider capacity, offers, payments, status history, idempotency records, and dispatch outbox records.
- **Redis — fast operational data:** rider GEO indexes, last-seen tracking, and dispatch stream messages.
- **Spring Boot — application boundary:** authentication, validation, domain rules, transactions, APIs, and background processing.

### Dispatch is asynchronous

When an order becomes `READY`, the application records the dispatch event in the database transaction through the outbox. A publisher forwards pending events to Redis Streams, where the dispatch worker consumes them. This keeps rider-search and offer creation out of the customer/restaurant HTTP request path.

### Rider location flow

Rider location updates are persisted to PostgreSQL and mirrored into Redis GEO/last-seen indexes. After-commit events are used to notify the tracking workflow, avoiding publication of tracking updates for a transaction that later rolls back.

---

## 🔒 Dispatch Reliability & Concurrency

Dispatch is the most concurrency-sensitive part of the system. Multiple workers, riders, and retry jobs can contend for the same order or rider.

The implementation combines database transactions, row-level locks, guarded updates, and uniqueness constraints.

```mermaid
sequenceDiagram
    autonumber
    participant Restaurant
    participant API
    participant DB as PostgreSQL
    participant Outbox
    participant Redis as Redis Stream
    participant Worker
    participant Rider

    Restaurant->>API: Mark order READY
    API->>DB: Validate transition + write outbox event
    DB-->>API: Commit transaction
    Outbox->>Redis: Publish dispatch event
    Redis->>Worker: Deliver stream message
    Worker->>DB: Lock and validate order
    Worker->>Redis: Find nearby online riders
    Worker->>DB: Reserve capacity + create offer
    Rider->>API: Accept offer
    API->>DB: Lock order/offer and assign atomically
    DB-->>API: Commit one assignment
    API-->>Rider: Acceptance result
```

### Correctness mechanisms

| Invariant | Protection |
|---|---|
| One active assignment per order | Order-level locking, live-offer checks, guarded assignment, and database constraints |
| No rider over capacity | Atomic capacity reservation with a database capacity constraint |
| No accepting an expired offer | Offer status and expiry are rechecked during acceptance |
| Expired offer releases reserved capacity | Expiry processing locks and updates the relevant records transactionally |
| Dispatch can recover after missed work | Outbox publishing and READY-order recovery |
| Duplicate stream delivery is safe | Worker revalidates current database state before creating an offer |
| Duplicate order submission is safe | Customer-scoped idempotency key |
| Replayed payment event is safe | Unique webhook event ID and payload consistency checks |

**Important:** Redis accelerates dispatch; it does not decide whether an order assignment is valid. PostgreSQL transactions and constraints enforce the critical invariants.

---

## 🔄 Order Lifecycle

The order lifecycle is controlled by validated status transitions. Invalid transitions are rejected, and successful changes are recorded in order status history.

```mermaid
stateDiagram-v2
    [*] --> PLACED
    PLACED --> ACCEPTED
    ACCEPTED --> READY
    READY --> PICKED_UP
    PICKED_UP --> DELIVERED

    PLACED --> CANCELLED
    ACCEPTED --> CANCELLED
    READY --> CANCELLED

    DELIVERED --> [*]
    CANCELLED --> [*]
```

Payment confirmation is checked before the restaurant can proceed with payment-dependent acceptance/ready transitions. Authorization and ownership rules are applied by the order services and secured endpoints.

---

## 🛠️ Technology Stack

| Layer | Technology | Usage |
|---|---|---|
| Language | Java 21 | Backend implementation |
| Framework | Spring Boot 4 | REST APIs and application services |
| Security | Spring Security + JWT | Authentication and authorization |
| Relational database | PostgreSQL 17 | Durable state and transactional guarantees |
| Cache / geo / queue | Redis 8 | GEO indexes, last-seen data, Redis Streams |
| Database migrations | Flyway | Versioned schema management |
| API documentation | Springdoc OpenAPI | Swagger UI and OpenAPI JSON |
| Live updates | Server-Sent Events | Order tracking stream |
| Containerization | Docker + Compose | Reproducible local/deployment environment |
| Cloud target | AWS EC2 | Application hosting |

---

## 🔌 API Reference

Interactive API documentation is exposed by the running application:

- Swagger UI: `http://localhost:8080/docs`
- OpenAPI JSON: `http://localhost:8080/v3/api-docs`

### Main endpoints

| Method | Endpoint | Purpose |
|---|---|---|
| `POST` | `/api/auth/register` | Register an account |
| `POST` | `/api/auth/login` | Authenticate and obtain a JWT |
| `POST` | `/api/orders` | Create an order; send `Idempotency-Key` |
| `GET` | `/api/orders/{id}` | Retrieve order details |
| `POST` | `/api/orders/{id}/status` | Request an order status transition |
| `POST` | `/api/riders/{id}/location` | Submit a rider location update |
| `GET` | `/api/riders/{id}/offers` | Retrieve rider offers |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | Accept a rider offer |
| `GET` | `/api/orders/{id}/track` | Subscribe to order tracking via SSE |
| `POST` | `/api/payments/webhook` | Receive a signed payment event |
| `POST` | `/api/support/ask` | Ask the customer-support endpoint |
| `POST` | `/api/eval/actors` | Create evaluator actors when enabled |
| `GET` | `/actuator/health` | Application health check |

Protected endpoints require:

```http
Authorization: Bearer <JWT>
```

Order creation requires an idempotency key:

```http
Idempotency-Key: <unique-client-generated-key>
```

### Error response

The application uses a consistent structured error response. A representative response is:

```json
{
  "error": {
    "code": "VALIDATION_ERROR",
    "message": "Invalid request",
    "details": {}
  },
  "timestamp": "2026-12-24T09:00:00Z",
  "path": "/api/orders"
}
```

The exact error code and details depend on the failure.

---

## 🚀 Quick Start

### Prerequisites

- Docker Engine
- Docker Compose
- Git

For running outside Docker, install Java 21 and Maven 3.9+ and provide PostgreSQL 17 and Redis 8.

### 1. Clone the repository

```bash
git clone https://github.com/Md-Kaif-coder/tomato-live.git
cd tomato-live
```

### 2. Create the environment file

Copy `.env.example` to `.env` and fill in the values:

```env
DB_PASSWORD=replace_with_a_strong_database_password
JWT_SECRET_BASE64=replace_with_a_base64_secret
WEBHOOK_SECRET=whsec_aiopen_r2_test
EVAL_ENABLED=false
GEMINI_API_KEY=
```

Generate a Base64-encoded JWT secret with:

```bash
openssl rand -base64 48
```

Keep `.env` private. Do not commit secrets to Git.

### 3. Build and start the application

```bash
docker compose up -d --build
```

### 4. Check container status

```bash
docker compose ps
```

### 5. Check application health

```bash
curl http://localhost:8080/actuator/health
```

Open Swagger UI:

```text
http://localhost:8080/docs
```

### Stop the application

```bash
docker compose down
```

This stops and removes containers but preserves named database and Redis volumes. **Do not use `docker compose down -v` if you need to retain local data.**

---

## ⚙️ Configuration

| Variable | Required | Purpose |
|---|---:|---|
| `DB_PASSWORD` | Yes | PostgreSQL password used by Compose and the application |
| `JWT_SECRET_BASE64` | Yes | Base64-encoded JWT signing secret |
| `WEBHOOK_SECRET` | Yes for webhook verification | HMAC secret; evaluator environment must use `whsec_aiopen_r2_test` |
| `EVAL_ENABLED` | Optional | Enables evaluator actor creation; default is `false` |
| `GEMINI_API_KEY` | Optional | API key for Gemini-backed support phrasing |
| `GEMINI_MODEL` | Optional | Gemini model override |
| `GEMINI_BASE_URL` | Optional | Gemini API base URL override |
| `DB_URL` | Optional | JDBC URL override |
| `DB_USERNAME` | Optional | Database username override |
| `REDIS_HOST` | Optional | Redis hostname override |
| `REDIS_PORT` | Optional | Redis port override |
| `PORT` | Optional | Application HTTP port override |

The Docker Compose service supplies the internal database and Redis hostnames. For the evaluator deployment, enable the evaluator endpoint and set the required webhook secret explicitly.

---

## 🧪 Try the Evaluator Flow

The evaluator actor endpoint is disabled by default. Enable it in the environment:

```env
EVAL_ENABLED=true
```

Restart/recreate the application after changing environment variables:

```bash
docker compose up -d --build
```

Create test actors:

```bash
curl -X POST http://localhost:8080/api/eval/actors \
  -H "Content-Type: application/json" \
  -d '{
    "riders": 3,
    "restaurants": 1,
    "customers": 1,
    "near": {
      "lat": 28.6139,
      "lng": 77.2090
    },
    "rider_capacity": 2
  }'
```

The response provides the generated actor details and tokens. Use the relevant token as a Bearer token when calling protected endpoints.

The evaluator-facing rider offers endpoint returns an `offers` collection containing offer and order identifiers.

---

## 🔑 Test Logins

| Role | How to get credentials |
|---|---|
| Customer, Restaurant, Rider | Call `POST /api/eval/actors` (needs `EVAL_ENABLED=true`). The response contains each actor's `id` and a ready-to-use JWT `token`. |
| Any role | Call `POST /api/auth/register`, then `POST /api/auth/login` to receive a JWT. |
| Admin | Register or create an account with the `ADMIN` role. |

Authorization quick check: a request without a token returns `401`, and a token with the wrong role (for example a rider token on a customer-only endpoint) returns `403`.

---

## 💳 Payment Webhook Security

Endpoint:

```http
POST /api/payments/webhook
```

Expected signature header:

```text
X-Signature: t=<unix_timestamp>,v1=<hex_hmac_sha256>
```

The HMAC-SHA256 signature is calculated over:

```text
<timestamp>.<raw_request_body>
```

The webhook handler:

- Verifies the signature against the raw request bytes.
- Uses constant-time signature comparison.
- Rejects timestamps outside the accepted tolerance window.
- Validates the event type and payload.
- Deduplicates webhook events by event ID.
- Rejects conflicting reuse of an event ID.
- Locks the order and verifies the payment amount before recording payment success.

For the challenge evaluator, configure:

```env
WEBHOOK_SECRET=whsec_aiopen_r2_test
```

Do not use the evaluator secret as a production secret.

---

## 📡 Live Order Tracking

Endpoint:

```http
GET /api/orders/{id}/track
```

Tomato Live exposes order tracking through **Server-Sent Events (SSE)**. Authorized clients can subscribe to updates for an order.

Example:

```bash
curl -N \
  -H "Authorization: Bearer <JWT>" \
  http://localhost:8080/api/orders/<order-id>/track
```

The tracking workflow uses persisted order/rider state and tracking events to provide current order status, rider-location information, and ETA-related updates.

ETA is an estimate, not a traffic-aware navigation prediction. Actual arrival time can vary with road conditions and rider movement.

---

## ✅ Testing & Verification

Run the automated test suite from the project root:

```bash
mvn test
```

The project has integration coverage across core workflows, including:

| Area | Verification focus |
|---|---|
| Authentication & authorization | Protected routes, role restrictions, ownership checks |
| Order management | Creation, idempotency, lifecycle transitions |
| Rider location | Location persistence and tracking event flow |
| Dispatch | Offer creation, expiry, retries, concurrency and capacity |
| Payments | Signature validation, duplicate events, amount validation |
| Support | Tool execution, order authorization, delay classification |
| Tracking | Tracking snapshot and event delivery behavior |

A previous full regression run completed with **94 tests passing and no failures/errors**. Subsequent tracking-event changes were separately verified with the targeted tracking tests (3/3 passing). Run the full suite again after the final code changes before treating that earlier full-suite result as the final release result.

A dispatch simulation was also exercised with 100 riders, 300 orders, and 30 workers; the recorded run reported zero duplicate live assignments and zero rider-capacity violations.

---

## 📁 Project Structure

```text
src/
├── main/
│   ├── java/com/tomato/live/
│   │   ├── auth/          # Registration, login and JWT
│   │   ├── user/          # User accounts and roles
│   │   ├── order/         # Orders, items, lifecycle and idempotency
│   │   ├── rider/         # Rider profiles, capacity and location
│   │   ├── restaurant/    # Restaurant profile and ownership
│   │   ├── dispatch/      # Outbox, stream worker, offers and retries
│   │   ├── tracking/      # Tracking snapshots, events and SSE
│   │   ├── payment/       # Payment webhook verification and processing
│   │   ├── support/       # Support tools and delay classification
│   │   ├── eval/          # Evaluator actor endpoint
│   │   ├── config/        # Security and application configuration
│   │   └── common/        # Shared errors and common infrastructure
│   └── resources/
│       ├── db/migration/  # Flyway schema migrations
│       └── application.properties
└── test/
    ├── java/              # Unit and integration tests
    └── resources/         # Test configuration
```

---

## 🧠 Engineering Decisions

| Decision | Why it was chosen |
|---|---|
| Modular monolith | Keeps deployment and operations simple while preserving domain boundaries |
| PostgreSQL as source of truth | Transactions, row locks, indexes, and constraints protect critical invariants |
| Redis for geo and stream workloads | Efficient location lookup and asynchronous dispatch delivery |
| Transactional outbox | Prevents the database state change and dispatch-event record from drifting apart |
| Database-side capacity reservation | Prevents concurrent workers from overbooking a rider |
| Redis Streams for dispatch | Decouples order updates from rider matching and supports consumer-group processing |
| SSE for tracking | Fits one-way server-to-client updates with a straightforward HTTP interface |
| Tool-grounded support | Keeps order facts tied to backend tool results rather than unsupported model guesses |

---

## ⚖️ Known Trade-offs

- ETA is an estimate and is not based on live traffic routing.
- The current architecture is a modular monolith rather than independently deployed microservices.
- Redis is an operational acceleration layer; PostgreSQL remains authoritative for business state.
- SSE is a one-way streaming mechanism; clients use normal HTTP APIs for commands.
- Gemini integration is optional and depends on external API availability and configuration.
- A public deployment should be treated as verified only after the latest commit is deployed and the evaluator-facing endpoints are checked against that deployment.

---

## 🤖 AI Usage Log

AI tools were used as development assistants during implementation and review. Every design decision was reviewed, tested, and can be explained in the walkthrough.

| Area | Tool | Used for | What I verified or changed |
|---|---|---|---|
| Project setup | ChatGPT, Claude | Docker, Compose and Spring configuration | Ran every step locally; fixed the timezone issue and the Docker build context issue |
| Schema design | ChatGPT, Claude | Schema review | Added capacity reservation, one-live-offer partial unique index; removed a constraint that blocked late-accept tests |
| Dispatch and concurrency | ChatGPT, Claude | Design review of race conditions | Verified with concurrent integration tests and the dispatch simulation |
| README | ChatGPT, Claude | Structure and wording | Checked every claim against the code and test results |

---

<div align="center">

### Built with care by [Md. Kaif](https://github.com/Md-Kaif-coder)

**Java · Spring Boot · PostgreSQL · Redis · Docker · AWS**

*Tomato Live — reliable dispatch, accountable state, and live delivery visibility.*

</div>
