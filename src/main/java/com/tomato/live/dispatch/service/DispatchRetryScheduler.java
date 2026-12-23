
package com.tomato.live.dispatch.service;

import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class DispatchRetryScheduler {

    private final JdbcTemplate jdbcTemplate;
    private final boolean workersEnabled;

    public DispatchRetryScheduler(
            JdbcTemplate jdbcTemplate,
            @Value("${app.dispatch.workers-enabled:true}")
            boolean workersEnabled
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.workersEnabled = workersEnabled;
    }

    /*
     * Scheduled wrapper.
     * Bean remains available even when workers are disabled.
     */
    @Scheduled(fixedDelayString = "${app.dispatch.expiry-poll-ms:1000}")
    public void scheduledExpirePendingOffers() {
        if (workersEnabled) {
            expirePendingOffers();
        }
    }

    /*
     * Lock order:
     * ORDER -> OFFER -> RIDER
     *
     * Matches OfferService.acceptOffer().
     */
    @Transactional
    public void expirePendingOffers() {

        List<ExpiredOffer> candidates = jdbcTemplate.query(
                """
                SELECT id, order_id
                FROM dispatch_offers
                WHERE status = 'PENDING'
                  AND expires_at <= NOW()
                ORDER BY expires_at
                LIMIT 50
                """,
                (rs, rowNum) -> new ExpiredOffer(
                        rs.getObject("id", UUID.class),
                        rs.getObject("order_id", UUID.class)
                )
        );

        for (ExpiredOffer candidate : candidates) {

            // 1. Lock order first.
            List<UUID> lockedOrders = jdbcTemplate.query(
                    """
                    SELECT id
                    FROM orders
                    WHERE id = ?
                    FOR UPDATE
                    """,
                    (rs, rowNum) -> rs.getObject("id", UUID.class),
                    candidate.orderId()
            );

            if (lockedOrders.isEmpty()) {
                continue;
            }

            // 2. Lock offer and recheck its state.
            List<UUID> riderIds = jdbcTemplate.query(
                    """
                    SELECT rider_id
                    FROM dispatch_offers
                    WHERE id = ?
                      AND order_id = ?
                      AND status = 'PENDING'
                      AND expires_at <= NOW()
                    FOR UPDATE
                    """,
                    (rs, rowNum) -> rs.getObject("rider_id", UUID.class),
                    candidate.id(),
                    candidate.orderId()
            );

            if (riderIds.isEmpty()) {
                continue;
            }

            UUID riderId = riderIds.get(0);

            // 3. Expire offer exactly once.
            int expired = jdbcTemplate.update(
                    """
                    UPDATE dispatch_offers
                    SET status = 'EXPIRED',
                        responded_at = NOW()
                    WHERE id = ?
                      AND status = 'PENDING'
                      AND expires_at <= NOW()
                    """,
                    candidate.id()
            );

            if (expired != 1) {
                continue;
            }

            // 4. Release rider reservation.
            int released = jdbcTemplate.update(
                    """
                    UPDATE riders
                    SET reserved_orders = reserved_orders - 1
                    WHERE id = ?
                      AND reserved_orders > 0
                    """,
                    riderId
            );

            if (released != 1) {
                throw new IllegalStateException(
                        "Could not release reservation for rider "
                                + riderId
                                + ", expired offer "
                                + candidate.id()
                );
            }

            // 5. Re-enqueue order for next rider.
            enqueueOrderForDispatch(candidate.orderId());
        }
    }

    @Scheduled(fixedDelayString = "${app.dispatch.retry-poll-ms:5000}")
    public void scheduledRequeueUnassignedReadyOrders() {
        if (workersEnabled) {
            requeueUnassignedReadyOrders();
        }
    }

    /*
     * Re-enqueue READY orders without an assigned rider
     * and without a pending/accepted offer.
     */
    @Transactional
    public void requeueUnassignedReadyOrders() {

        jdbcTemplate.update(
                """
                INSERT INTO dispatch_outbox
                    (order_id, event_type, status, available_at)
                SELECT
                    o.id,
                    'ORDER_READY',
                    'PENDING',
                    NOW()
                FROM orders o
                WHERE o.status = 'READY'
                  AND o.rider_id IS NULL
                  AND NOT EXISTS (
                      SELECT 1
                      FROM dispatch_offers offer
                      WHERE offer.order_id = o.id
                        AND offer.status IN ('PENDING', 'ACCEPTED')
                  )
                ON CONFLICT (order_id, event_type)
                DO UPDATE SET
                    status = 'PENDING',
                    available_at = NOW(),
                    published_at = NULL,
                    last_error = NULL
                WHERE dispatch_outbox.status <> 'PENDING'
                """
        );
    }

    private void enqueueOrderForDispatch(UUID orderId) {

        jdbcTemplate.update(
                """
                INSERT INTO dispatch_outbox
                    (order_id, event_type, status, available_at)
                VALUES (?, 'ORDER_READY', 'PENDING', NOW())
                ON CONFLICT (order_id, event_type)
                DO UPDATE SET
                    status = 'PENDING',
                    available_at = NOW(),
                    published_at = NULL,
                    last_error = NULL
                """,
                orderId
        );
    }

    private record ExpiredOffer(
            UUID id,
            UUID orderId
    ) {
    }
}
