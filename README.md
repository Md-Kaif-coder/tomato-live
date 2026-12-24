# 🍅 Tomato Live

### Real-Time Food Order Dispatch & Rider Tracking Backend

A backend system for food delivery operations, built around reliable order processing, asynchronous rider dispatch, location tracking, payment verification, and AI-powered customer support.

**Built for AccioJob India AI Open — Round 2 | Backend Software Engineer (Build)**

[![Java](https://img.shields.io/badge/Java-21-orange)](https://www.java.com/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.0-brightgreen)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-17-blue)](https://www.postgresql.org/)
[![Redis](https://img.shields.io/badge/Redis-8-red)](https://redis.io/)
[![Docker](https://img.shields.io/badge/Docker-Compose-blue)](https://www.docker.com/)
[![AWS](https://img.shields.io/badge/Deployed-AWS%20EC2-orange)](https://aws.amazon.com/ec2/)

| Resource | Link |
|---|---|
| GitHub Repository | https://github.com/Md-Kaif-coder/tomato-live |
| Live API | http://16.4.54.27:8080 |
| Swagger UI | http://16.4.54.27:8080/docs |
| OpenAPI JSON | http://16.4.54.27:8080/v3/api-docs |
| Health Check | http://16.4.54.27:8080/actuator/health |
| Architecture | [ARCHITECTURE.md](ARCHITECTURE.md) |

---

## 1. Problem Statement

Tomato Live addresses the backend challenges of a food delivery platform handling approximately **50,000 orders per day in a single city**.

The system needs to:

- Process orders reliably without creating duplicates.
- Dispatch orders asynchronously when restaurants mark them READY.
- Find nearby available riders.
- Prevent assigning one order to multiple riders.
- Prevent riders from exceeding their delivery capacity.
- Track rider locations and provide customers with order updates.
- Verify payment webhooks securely.
- Answer customer questions using actual order information.

The primary engineering focus is **correctness under concurrency, reliable state transitions, and integration between backend modules.**

## 2. Technology Stack

| Layer | Technology |
|---|---|
| Language | Java 21 |
| Backend Framework | Spring Boot 4 |
| API Security | Spring Security, JWT |
| Database | PostgreSQL 17 |
| Cache and Geospatial Data | Redis 8 |
| Database Migrations | Flyway |
| ORM | Spring Data JPA |
| Real-time Communication | Server-Sent Events (SSE) |
| AI Integration | Google Gemini API |
| API Documentation | OpenAPI / Swagger |
| Containerization | Docker, Docker Compose |
| Deployment | AWS EC2 |
| Build Tool | Maven |

## 3. Architecture Overview

Tomato Live follows a **Modular Monolith Architecture**.

PostgreSQL acts as the primary source of truth for orders, riders, payments, dispatch records, and order history. Redis is used for fast location and geospatial operations.

```mermaid
flowchart TD
    C[Customer]
    R[Restaurant]
    D[Rider]
    P[Payment Provider]

    subgraph APP["Tomato Live - Spring Boot"]
        API[REST API]
        AUTH[Authentication and Authorization]
        ORDER[Order Management]
        LOC[Rider Location]
        DISPATCH[Dispatch Worker]
        TRACK[Tracking and ETA]
        PAYMENT[Payment Webhook]
        SUPPORT[AI Support]
    end

    PG[(PostgreSQL)]
    REDIS[(Redis)]

    C --> API
    R --> API
    D --> API
    P --> PAYMENT

    API --> AUTH
    API --> ORDER
    API --> LOC
    ORDER --> PG
    ORDER --> DISPATCH
    DISPATCH --> PG
    DISPATCH --> REDIS
    LOC --> REDIS
    LOC --> PG
    TRACK --> PG
    TRACK --> REDIS
    PAYMENT --> PG
    SUPPORT --> PG
    SUPPORT --> REDIS
```

### Architectural Principles

1. **Modular monolith:** One deployable application with separated business modules.
2. **Database as source of truth:** Critical business state is persisted in PostgreSQL.
3. **Redis for performance:** Geospatial rider lookup and fast location access.
4. **Asynchronous dispatch:** Dispatch processing is separated from the order-status HTTP request.
5. **Database-backed correctness:** Transactions, conditional updates, and constraints protect critical operations.
6. **Environment-based configuration:** Secrets and deployment configuration are not stored in source code.

## 4. Mandatory Module Implementation Status

| Module | Requirement | Implementation Status |
|---|---|---|
| M1 | Authentication, JWT, roles, validation and consistent errors | Implemented; verify role-wise authorization against the final deployed build |
| M2 | Order creation, idempotency and lifecycle transitions | Implemented |
| M3 | Rider location storage and offline detection | Location persistence in PostgreSQL and Redis implemented |
| M4 | Asynchronous dispatch, offers and capacity protection | Dispatch implementation present; validate complete evaluator flow |
| M5 | Live tracking and ETA | SSE and tracking functionality present; rider-location event publishing has a remaining limitation |
| M6 | Signed and idempotent payment webhook | Implemented |
| M7 | AI customer support using real order data | Implemented; live support flow tested |

**Additional requirements**

| Requirement | Status |
|---|---|
| Evaluator actor endpoint | Implemented |
| Rider offers evaluator endpoint | Verify final response contract |
| OpenAPI documentation | Available at `/docs` |
| Docker deployment | Deployed on AWS EC2 |
| G1 — Dispatch race integration tests | Test suite includes concurrency-related coverage; confirm final test run |
| G2 — 200-order / 100-rider simulator | Not claimed as completed |

> Status is intentionally conservative. A module being present in the code does not automatically mean every evaluator scenario has been verified.

## 5. Order Lifecycle

The order lifecycle follows the required state sequence:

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
```

| Status | Meaning |
|---|---|
| PLACED | Order has been created |
| ACCEPTED | Restaurant has accepted the order after payment confirmation |
| READY | Restaurant has prepared the order |
| PICKED_UP | Assigned rider has collected the order |
| DELIVERED | Order has been delivered |
| CANCELLED | Order has been cancelled under the applicable cancellation rules |

Order status transitions are handled through backend validation and transactional persistence. Order status changes are recorded in `order_status_history`.

## 6. Dispatch and Concurrency Handling

Dispatch is a critical part of Tomato Live.

When an order reaches `READY`, the backend initiates asynchronous dispatch processing rather than performing rider assignment directly inside the status-update request.

### Dispatch Flow

```mermaid
sequenceDiagram
    participant Restaurant
    participant API
    participant DB as PostgreSQL
    participant Worker as Dispatch Worker
    participant Redis
    participant Rider

    Restaurant->>API: Mark order READY
    API->>DB: Persist status and dispatch work
    API-->>Restaurant: Response
    Worker->>DB: Read pending dispatch work
    Worker->>Redis: Find nearby online riders
    Worker->>DB: Reserve rider capacity
    Worker->>DB: Create rider offer
    Rider->>API: Accept offer
    API->>DB: Validate offer and assign rider
    API-->>Rider: Acceptance result
```

### Concurrency Safety

The implementation uses database-level safeguards for critical operations.

| Problem | Protection |
|---|---|
| Duplicate order creation | Idempotency key associated with customer |
| Multiple riders assigned to one order | Database constraints and conditional assignment |
| Rider capacity exceeded | Conditional capacity reservation and database constraint |
| Expired offer accepted late | Offer status and expiry validation |
| Duplicate payment webhook | Event ID deduplication |
| Concurrent database updates | Transactional operations and conditional updates |

### Rider Capacity

Rider availability is determined using capacity-related fields:

- `capacity`
- `active_orders`
- `reserved_orders`

The system reserves capacity during dispatch and updates the relevant counters as orders progress.

### Offer Expiry

Rider offers have a limited acceptance window. The required evaluator scenario uses a **30-second offer window**. Expired offers must not be accepted as valid assignments.

### Offline Riders

Rider availability uses last-seen information. A rider whose last location update is older than **60 seconds** is considered offline for dispatch eligibility.

## 7. Rider Location and Geospatial Search

Rider location updates are handled through:

`POST /api/riders/{id}/location`

Location data is maintained using:

- PostgreSQL for persisted rider location information.
- Redis GEO for geospatial lookup.
- Redis sorted-set last-seen tracking.

The intended location update interval is every **5 seconds**.

Redis helps identify nearby riders without requiring expensive database geospatial scans for every dispatch operation.

## 8. Live Tracking and ETA

Endpoint:

`GET /api/orders/{id}/track`

Tomato Live uses **Server-Sent Events (SSE)** for server-to-client tracking updates.

Tracking is designed to expose order progress and relevant rider information to the customer.

ETA is an approximation based on location and distance, rather than a traffic-aware navigation estimate.

**Known limitation:** Rider location persistence is implemented, but location updates are not yet fully connected to the tracking event publisher. Therefore, continuous live rider-movement events should not be considered fully verified.

## 9. Payment Webhook — M6

Endpoint:

`POST /api/payments/webhook`

The webhook validates payment events using HMAC-SHA256.

### Required Request Format

Header:

```text
X-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256>
```

Signature input:

```text
<t>.<raw request body>
```

Required evaluator event body:

```json
{
  "id": "evt_1001",
  "type": "payment.succeeded",
  "data": {
    "order_id": "ORDER_UUID",
    "amount": 499.00
  }
}
```

### Security and Reliability

- HMAC-SHA256 signature verification.
- Timestamp validation.
- Event ID deduplication.
- Payment amount validation against the order.
- Duplicate webhook processing protection.
- Order acceptance is gated on successful payment confirmation.

**Evaluator webhook secret:**

```text
whsec_aiopen_r2_test
```

Configure it through the `WEBHOOK_SECRET` environment variable. Never commit production secrets.

## 10. AI-Powered Customer Support — M7

Endpoint:

`POST /api/support/ask`

The support module helps customers ask questions such as:

- Where is my order?
- Why is my order late?

The support service retrieves information through backend tools instead of allowing the language model to invent order status or rider details.

### Design

```mermaid
flowchart TD
    Q[Customer Question]
    S[Support Service]
    T[Support Tool Executor]
    DB[(PostgreSQL)]
    R[(Redis)]
    AI[Gemini API]
    A[Customer Answer]

    Q --> S
    S --> T
    T --> DB
    T --> R
    T --> S
    S --> AI
    AI --> A
```

### Important Principles

- Order ownership is checked before exposing order details.
- Order status comes from actual backend data.
- Rider information is retrieved through backend services.
- Delay classification is based on available operational data.
- AI is used to formulate a customer-friendly response, not to fabricate facts.

If a fact is unavailable, the system should not present it as confirmed.

## 11. API Reference

Interactive API documentation:

**Swagger:** http://16.4.54.27:8080/docs

**OpenAPI JSON:** http://16.4.54.27:8080/v3/api-docs

| Method | Endpoint | Purpose |
|---|---|---|
| POST | `/api/auth/register` | User registration |
| POST | `/api/auth/login` | User login and JWT |
| POST | `/api/orders` | Create an order |
| GET | `/api/orders/{id}` | Retrieve order details |
| POST | `/api/orders/{id}/status` | Update order status |
| POST | `/api/riders/{id}/location` | Update rider location |
| GET | `/api/riders/{id}/offers` | Retrieve rider offers |
| POST | `/api/riders/{id}/offers/{offerId}/accept` | Accept rider offer |
| GET | `/api/orders/{id}/track` | SSE tracking |
| POST | `/api/payments/webhook` | Payment webhook |
| POST | `/api/support/ask` | AI customer support |
| POST | `/api/eval/actors` | Generate evaluator actors |
| GET | `/actuator/health` | Application health |

### Order Creation

`POST /api/orders`

Required header:

```text
Idempotency-Key: <unique-key>
```

The evaluator expects the order response to expose:

```json
{
  "id": "ORDER_UUID",
  "status": "PLACED",
  "total": 499.00
}
```

### Evaluator Hook 1 — Create Actors

`POST /api/eval/actors`

Enable the endpoint using:

```text
EVAL_ENABLED=true
```

Request:

```json
{
  "riders": 2,
  "restaurants": 1,
  "customers": 1,
  "near": {
    "lat": 28.9845,
    "lng": 77.7064
  },
  "rider_capacity": 2
}
```

Expected response contract:

```json
{
  "riders": [
    {
      "id": "RIDER_UUID",
      "token": "RIDER_JWT",
      "capacity": 2
    }
  ],
  "restaurants": [
    {
      "id": "RESTAURANT_UUID",
      "token": "RESTAURANT_JWT"
    }
  ],
  "customers": [
    {
      "id": "CUSTOMER_UUID",
      "token": "CUSTOMER_JWT"
    }
  ]
}
```

The generated tokens can be used directly in authenticated API requests.

### Evaluator Hook 2 — Rider Offers

`GET /api/riders/{id}/offers`

Expected response contract:

```json
{
  "offers": [
    {
      "offer_id": "OFFER_UUID",
      "order_id": "ORDER_UUID"
    }
  ]
}
```

### Authentication

Authenticated requests use:

```text
Authorization: Bearer <JWT>
```

Use the token belonging to the relevant actor.

## 12. Local Setup

### Prerequisites

- Java 21
- Maven
- Docker
- Docker Compose
- Git

### Clone Repository

```bash
git clone https://github.com/Md-Kaif-coder/tomato-live.git

cd tomato-live
```

### Configure Environment

Create a local `.env` file using the repository's example:

```bash
cp .env.example .env
```

Configure the required environment variables:

| Variable | Purpose |
|---|---|
| `DB_PASSWORD` | PostgreSQL password |
| `JWT_SECRET_BASE64` | Base64-encoded JWT signing secret |
| `WEBHOOK_SECRET` | Payment webhook signing secret |
| `EVAL_ENABLED` | Enables evaluator actor creation |
| `GEMINI_API_KEY` | Gemini API key for AI support |

Generate a JWT secret:

```bash
openssl rand -base64 48
```

Do not commit `.env` or any real API keys.

### Start the Application

```bash
docker compose up -d --build
```

Check running containers:

```bash
docker compose ps
```

Check application health:

```bash
curl http://localhost:8080/actuator/health
```

Expected health response:

```json
{
  "groups": [
    "liveness",
    "readiness"
  ],
  "status": "UP"
}
```

## 13. Testing

Run the test suite:

```bash
./mvnw clean verify
```

On Windows PowerShell:

```powershell
.\mvnw.cmd clean verify
```

### Test Coverage Areas

| Area | Test Objective |
|---|---|
| Authentication | JWT validation and access control |
| Orders | Order creation and lifecycle validation |
| Idempotency | Duplicate request handling |
| Dispatch | Offer creation and assignment safety |
| Rider capacity | Capacity reservation and release |
| Payment | Signature validation and duplicate event handling |
| AI support | Tool-based retrieval and order ownership |

**Test evidence:** Publish the final clean test summary after running the command against the exact commit submitted for evaluation. Do not treat an earlier run as proof that a later build passes.

### Load Testing

The project brief includes a target scenario involving 100 riders and 300 orders.

No benchmark result is claimed here unless the simulator has actually been executed and its results recorded.

## 14. Database Design

PostgreSQL stores the core business entities and transactional state.

Important entities include:

- Users
- Restaurants
- Riders
- Orders
- Order items
- Order status history
- Dispatch offers
- Payments
- Idempotency records
- Webhook event records
- Dispatch work records

Flyway manages database schema migrations.

Redis is used for location and geospatial data to reduce lookup latency.

See [ARCHITECTURE.md](ARCHITECTURE.md) for the detailed data model and design trade-offs.

## 15. Project Structure

The application follows a modular package structure.

```text
com.tomato.live
│
├── auth
├── common
├── config
├── dispatch
├── eval
├── order
├── payment
├── restaurant
├── rider
├── support
├── tracking
└── user
```

Each module owns a specific business responsibility and communicates through application services.

## 16. Design Decisions and Trade-offs

| Decision | Reason |
|---|---|
| Modular monolith | Simpler deployment while maintaining module boundaries |
| PostgreSQL source of truth | Transactional consistency for business-critical data |
| Redis GEO | Fast nearby-rider lookup |
| Database capacity checks | Protects against concurrent over-assignment |
| Idempotency keys | Prevents duplicate order creation |
| Signed webhooks | Protects payment processing from forged requests |
| SSE | Suitable for one-way customer tracking updates |
| Tool-grounded AI | Prevents unsupported order-status claims |

## 17. AI Usage Log

AI tools were used as development assistants during the project. Final implementation decisions, code changes, testing, and debugging were reviewed by the developer.

| Area | AI Assistance | Developer Work |
|---|---|---|
| Architecture | Discussion of modular monolith and backend design | Selected and implemented the project architecture |
| Database | Schema review and constraint discussions | Implemented and reviewed database migrations |
| Backend development | Debugging and implementation guidance | Integrated and tested Spring Boot modules |
| Concurrency | Discussion of race conditions and safe assignment | Implemented transactional safeguards |
| AI support | Tool-calling and response design guidance | Integrated support services with real order data |
| Documentation | README and architecture documentation assistance | Reviewed project behavior and documented limitations |

AI assistance was used as a development aid. It does not replace the developer's responsibility to understand and explain the implementation.



## 18. Deployment

The backend is deployed on AWS EC2 using Docker Compose.

| Component | Deployment |
|---|---|
| Spring Boot API | Docker container |
| PostgreSQL | Docker container with persistent storage |
| Redis | Docker container |
| Application Port | 8080 |

Live health endpoint:

http://16.4.54.27:8080/actuator/health

Swagger documentation:

http://16.4.54.27:8080/docs

---

## Author

**Md. Kaif**

B.Tech — Information Technology

GitHub: https://github.com/Md-Kaif-coder

Project: Tomato Live — AccioJob India AI Open, Round 2

**Built with Java, Spring Boot, PostgreSQL, Redis, Docker and AWS.**