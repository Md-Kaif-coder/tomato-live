package com.tomato.live.dispatch.service;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.tomato.live.dispatch.dto.OfferSummary;

@Service
public class OfferService {

    private final JdbcTemplate jdbcTemplate;

    public OfferService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public UUID acceptOffer(UUID riderId, UUID offerId) {

        // Step 1: Read order ID without locking.
        // This lets us acquire locks in a consistent order:
        // Order -> Offer -> Rider.
        List<UUID> orderIds = jdbcTemplate.query(
                """
                SELECT order_id
                FROM dispatch_offers
                WHERE id = ?
                """,
                (rs, rowNum) -> rs.getObject("order_id", UUID.class),
                offerId
        );

        if (orderIds.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Offer not found");
        }

        UUID orderId = orderIds.get(0);

        // Step 2: Lock the order first.
        List<String> orderStatuses = jdbcTemplate.query(
                """
                SELECT status
                FROM orders
                WHERE id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> rs.getString("status"),
                orderId
        );

        if (orderStatuses.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Order not found");
        }

        if (!"READY".equals(orderStatuses.get(0))) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Order is no longer ready for assignment");
        }

        // Step 3: Lock the offer after locking its order.
        List<OfferData> offers = jdbcTemplate.query(
                """
                SELECT id, order_id, rider_id, status
                FROM dispatch_offers
                WHERE id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> new OfferData(
                        rs.getObject("id", UUID.class),
                        rs.getObject("order_id", UUID.class),
                        rs.getObject("rider_id", UUID.class),
                        rs.getString("status")
                ),
                offerId
        );

        if (offers.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Offer not found");
        }

        OfferData offer = offers.get(0);

        if (!offer.orderId().equals(orderId)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Offer data changed unexpectedly");
        }

        if (!offer.riderId().equals(riderId)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "This offer belongs to another rider");
        }

        if (!"PENDING".equals(offer.status())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Offer is no longer pending");
        }

        // Step 4: Accept only if the offer is still within its 30-sec window.
        int accepted = jdbcTemplate.update(
                """
                UPDATE dispatch_offers
                SET status = 'ACCEPTED',
                    responded_at = NOW()
                WHERE id = ?
                  AND rider_id = ?
                  AND status = 'PENDING'
                  AND expires_at > NOW()
                """,
                offerId,
                riderId
        );

        if (accepted != 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Offer has expired or is no longer available");
        }

        // Step 5: Assign the rider only if the order is still unassigned.
        int assigned = jdbcTemplate.update(
                """
                UPDATE orders
                SET rider_id = ?,
                    updated_at = NOW(),
                    version = version + 1
                WHERE id = ?
                  AND status = 'READY'
                  AND rider_id IS NULL
                """,
                riderId,
                orderId
        );

        if (assigned != 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Order is already assigned");
        }

        // Step 6: Convert one reserved slot into one active order.
        int riderUpdated = jdbcTemplate.update(
                """
                UPDATE riders
                SET reserved_orders = reserved_orders - 1,
                    active_orders = active_orders + 1
                WHERE id = ?
                  AND reserved_orders > 0
                  AND active_orders + reserved_orders <= capacity
                """,
                riderId
        );

        if (riderUpdated != 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Rider reservation is no longer valid");
        }

        return orderId;
    }

    @Transactional(readOnly = true)
    public List<OfferSummary> getPendingOffers(UUID riderId) {

        return jdbcTemplate.query(
                """
                SELECT id, order_id
                FROM dispatch_offers
                WHERE rider_id = ?
                  AND status = 'PENDING'
                  AND expires_at > NOW()
                ORDER BY created_at
                """,
                (rs, rowNum) -> new OfferSummary(
                        rs.getObject("id", UUID.class),
                        rs.getObject("order_id", UUID.class)
                ),
                riderId
        );
    }

    private record OfferData(
            UUID id,
            UUID orderId,
            UUID riderId,
            String status
    ) {}
}