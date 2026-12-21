
-- ============================================================
-- TOMATO LIVE - INITIAL DATABASE SCHEMA
-- PostgreSQL 17 | Flyway V1
-- ============================================================

-- 1. USERS
CREATE TABLE users (
    id UUID PRIMARY KEY,
    email VARCHAR(255) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    name VARCHAR(100) NOT NULL,
    role VARCHAR(20) NOT NULL
        CHECK (role IN ('CUSTOMER', 'RESTAURANT', 'RIDER', 'ADMIN')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 2. RESTAURANTS
CREATE TABLE restaurants (
    id UUID PRIMARY KEY REFERENCES users(id),
    name VARCHAR(150) NOT NULL,
    lat DOUBLE PRECISION NOT NULL CHECK (lat BETWEEN -90 AND 90),
    lng DOUBLE PRECISION NOT NULL CHECK (lng BETWEEN -180 AND 180),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 3. RIDERS
CREATE TABLE riders (
    id UUID PRIMARY KEY REFERENCES users(id),
    capacity INT NOT NULL DEFAULT 2 CHECK (capacity > 0),
    active_orders INT NOT NULL DEFAULT 0,
    reserved_orders INT NOT NULL DEFAULT 0,
    is_available BOOLEAN NOT NULL DEFAULT TRUE,
    last_location_at TIMESTAMPTZ,
    lat DOUBLE PRECISION CHECK (lat BETWEEN -90 AND 90),
    lng DOUBLE PRECISION CHECK (lng BETWEEN -180 AND 180),

    CONSTRAINT rider_load_ok CHECK (
        active_orders >= 0
        AND reserved_orders >= 0
        AND active_orders + reserved_orders <= capacity
    )
);

CREATE INDEX idx_riders_available
    ON riders(is_available);

-- 4. ORDERS
CREATE TABLE orders (
    id UUID PRIMARY KEY,
    customer_id UUID NOT NULL REFERENCES users(id),
    restaurant_id UUID NOT NULL REFERENCES restaurants(id),
    rider_id UUID REFERENCES riders(id),

    status VARCHAR(20) NOT NULL DEFAULT 'PLACED'
        CHECK (status IN (
            'PLACED', 'ACCEPTED', 'READY',
            'PICKED_UP', 'DELIVERED', 'CANCELLED'
        )),

    payment_status VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        CHECK (payment_status IN ('PENDING', 'PAID', 'FAILED')),

    total NUMERIC(12,2) NOT NULL CHECK (total >= 0),

    delivery_lat DOUBLE PRECISION NOT NULL
        CHECK (delivery_lat BETWEEN -90 AND 90),
    delivery_lng DOUBLE PRECISION NOT NULL
        CHECK (delivery_lng BETWEEN -180 AND 180),

    version BIGINT NOT NULL DEFAULT 0 CHECK (version >= 0),

    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ready_at TIMESTAMPTZ,
    picked_up_at TIMESTAMPTZ,
    delivered_at TIMESTAMPTZ
);

CREATE INDEX idx_orders_customer_created
    ON orders(customer_id, created_at DESC);

CREATE INDEX idx_orders_status_created
    ON orders(status, created_at);

CREATE INDEX idx_orders_rider_status
    ON orders(rider_id, status);

CREATE INDEX idx_orders_restaurant_status
    ON orders(restaurant_id, status);

-- 5. ORDER ITEMS
CREATE TABLE order_items (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    name VARCHAR(150) NOT NULL,
    quantity INT NOT NULL CHECK (quantity > 0),
    unit_price NUMERIC(12,2) NOT NULL CHECK (unit_price >= 0)
);

CREATE INDEX idx_order_items_order
    ON order_items(order_id);

-- 6. ORDER STATUS HISTORY
CREATE TABLE order_status_history (
    id BIGSERIAL PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    from_status VARCHAR(20)
        CHECK (from_status IS NULL OR from_status IN (
            'PLACED', 'ACCEPTED', 'READY',
            'PICKED_UP', 'DELIVERED', 'CANCELLED'
        )),
    to_status VARCHAR(20) NOT NULL
        CHECK (to_status IN (
            'PLACED', 'ACCEPTED', 'READY',
            'PICKED_UP', 'DELIVERED', 'CANCELLED'
        )),
    changed_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_order_history_order_time
    ON order_status_history(order_id, changed_at);

-- 7. DISPATCH OFFERS
CREATE TABLE dispatch_offers (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders(id),
    rider_id UUID NOT NULL REFERENCES riders(id),

    status VARCHAR(20) NOT NULL
        CHECK (status IN (
            'PENDING', 'ACCEPTED', 'REJECTED',
            'EXPIRED', 'CANCELLED'
        )),

    expires_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    responded_at TIMESTAMPTZ,

    CONSTRAINT uq_order_rider_offer UNIQUE (order_id, rider_id),
    CONSTRAINT offer_expiry_valid CHECK (expires_at > created_at)
);

-- Only one pending or accepted offer per order.
CREATE UNIQUE INDEX uq_one_live_offer_per_order
    ON dispatch_offers(order_id)
    WHERE status IN ('PENDING', 'ACCEPTED');

CREATE INDEX idx_offers_rider_status
    ON dispatch_offers(rider_id, status);

CREATE INDEX idx_offers_pending_expiry
    ON dispatch_offers(expires_at)
    WHERE status = 'PENDING';

-- 8. PAYMENTS
-- Multiple attempts per order are allowed.
CREATE TABLE payments (
    id UUID PRIMARY KEY,
    order_id UUID NOT NULL REFERENCES orders(id),
    provider_payment_id VARCHAR(150) UNIQUE,
    amount NUMERIC(12,2) NOT NULL CHECK (amount >= 0),
    status VARCHAR(20) NOT NULL
        CHECK (status IN (
            'PENDING', 'SUCCEEDED', 'FAILED', 'REFUNDED'
        )),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_payments_order
    ON payments(order_id);

-- 9. IDEMPOTENCY KEYS
CREATE TABLE idempotency_keys (
    customer_id UUID NOT NULL REFERENCES users(id),
    idem_key VARCHAR(100) NOT NULL,
    request_hash VARCHAR(64) NOT NULL,
    order_id UUID NOT NULL REFERENCES orders(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),

    PRIMARY KEY (customer_id, idem_key)
);

-- 10. WEBHOOK EVENTS
CREATE TABLE webhook_events (
    event_id VARCHAR(150) PRIMARY KEY,
    event_type VARCHAR(100) NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_webhook_events_received
    ON webhook_events(received_at);
