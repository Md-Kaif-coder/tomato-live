# Tomato Live

**Real-Time Food Order Dispatch and Tracking Backend**

Tomato Live is a modular monolith backend for food-order management, asynchronous rider dispatch, live location tracking, payment webhook processing, and AI-assisted customer support.

## Tech Stack

- Java 21
- Spring Boot 4
- Spring Security and JWT
- PostgreSQL 17
- Redis 8
- Spring Data JPA
- Flyway
- Docker and Docker Compose
- Springdoc OpenAPI / Swagger UI
- Server-Sent Events (SSE)

## Core Modules

- **M1 G혀 Authentication:** JWT-based authentication, roles, and authorization.
- **M2 G혀 Order Management:** Order creation, idempotency, and lifecycle transitions.
- **M3 G혀 Rider Location:** Location ingestion and Redis GEO-based location storage.
- **M4 G혀 Dispatch:** Asynchronous rider dispatch, offers, reservation management, and retries.
- **M5 G혀 Tracking:** Live order tracking, status events, and ETA support.
- **M6 G혀 Payments:** Signed payment webhook verification and idempotent event processing.
- **M7 G혀 AI Support:** Customer support tools with order context and delay classification.

## Architecture

Tomato Live follows a modular monolith architecture.

- PostgreSQL is the source of truth.
- Redis supports fast rider-location lookups and dispatch streams.
- Dispatch processing is asynchronous.
- Database transactions protect order and rider assignment operations.
- SSE provides live order-tracking updates.

## Prerequisites

- Java 21
- Maven 3.9+
- Docker and Docker Compose
- PostgreSQL 17 (for non-Docker local setup)
- Redis 8 (for non-Docker local setup)

## Environment Variables

Create a `.env` file in the project root:

```env
DB_PASSWORD=your_database_password
JWT_SECRET_BASE64=your_base64_encoded_secret
WEBHOOK_SECRET=whsec_aiopen_r2_test
EVAL_ENABLED=false
GEMINI_API_KEY=
```

Never commit `.env` or production secrets.

## Run with Docker Compose

```bash
docker compose up -d --build
```

Check services:

```bash
docker compose ps
```

Check application health:

```bash
curl http://localhost:8080/actuator/health
```

Stop services without deleting persistent database volumes:

```bash
docker compose down
```

## Run Locally

Start PostgreSQL and Redis, configure the required environment variables, and run:

```bash
mvn spring-boot:run
```

Run tests:

```bash
mvn test
```

## API Documentation

After starting the application:

- Swagger UI: `/docs`
- OpenAPI JSON: `/v3/api-docs`

## Main API Endpoints

| Method | Endpoint | Purpose |
|---|---|---|
| POST | `/api/auth/register` | Register user |
| POST | `/api/auth/login` | Authenticate user |
| POST | `/api/orders` | Create order |
| POST | `/api/orders/{id}/status` | Update order status |
| GET | `/api/orders/{id}` | Get order details |
| POST | `/api/riders/{id}/location` | Update rider location |
| GET | `/api/riders/{id}/offers` | Get rider offers |
| POST | `/api/riders/{id}/offers/{offerId}/accept` | Accept dispatch offer |
| GET | `/api/orders/{id}/track` | Stream live tracking events |
| POST | `/api/payments/webhook` | Process signed payment webhook |
| POST | `/api/support/ask` | Ask customer support |

## Payment Webhook

The webhook verifies an HMAC-SHA256 signature over the raw request body using the configured webhook secret.

Expected header format:

```text
X-Signature: t=<unix_timestamp>,v1=<hex_signature>
```

For the evaluator environment, configure the required webhook secret:

```text
whsec_aiopen_r2_test
```

## Evaluator Actors

The evaluator actor endpoint is:

```text
POST /api/eval/actors
```

Enable it in the evaluator environment using:

```env
EVAL_ENABLED=true
```

## Security

- JWT authentication
- Role-based access control
- Ownership checks for protected resources
- Stateless API security
- Signed payment webhook validation

## License

This project was developed for the AccioJob India AI Open Round 2 backend engineering build challenge.
