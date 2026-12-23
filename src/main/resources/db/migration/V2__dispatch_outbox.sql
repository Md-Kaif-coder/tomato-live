
-- ============================================================
-- TOMATO LIVE - M4 DISPATCH OUTBOX
-- PostgreSQL 17 | Flyway V2
-- ============================================================

CREATE TABLE dispatch_outbox (
    id BIGSERIAL PRIMARY KEY,

    order_id UUID NOT NULL REFERENCES orders(id),

    event_type VARCHAR(50) NOT NULL
        CHECK (event_type IN ('ORDER_READY')),

    status VARCHAR(20) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'PUBLISHED', 'FAILED')),

    attempts INT NOT NULL DEFAULT 0
        CHECK (attempts >= 0),

    available_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    published_at TIMESTAMPTZ,

    last_error VARCHAR(1000),

    CONSTRAINT uq_dispatch_outbox_order_event
        UNIQUE (order_id, event_type)
);

CREATE INDEX idx_dispatch_outbox_pending
    ON dispatch_outbox (available_at, id)
    WHERE status = 'PENDING';

CREATE INDEX idx_dispatch_outbox_order
    ON dispatch_outbox (order_id);
