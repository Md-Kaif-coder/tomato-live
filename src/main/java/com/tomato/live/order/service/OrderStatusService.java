
package com.tomato.live.order.service;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.tomato.live.order.dto.UpdateOrderStatusResponse;
import com.tomato.live.order.entity.Order;
import com.tomato.live.order.entity.OrderStatus;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.user.entity.UserRole;

@Service
public class OrderStatusService {

    private final OrderRepository orderRepository;
    private final JdbcTemplate jdbcTemplate;

    public OrderStatusService(
            OrderRepository orderRepository,
            JdbcTemplate jdbcTemplate) {
        this.orderRepository = orderRepository;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional
    public UpdateOrderStatusResponse updateStatus(
            UUID orderId,
            UUID actorId,
            UserRole role,
            OrderStatus targetStatus) {

        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Order not found"));

        OrderStatus previousStatus = order.getStatus();

        int updatedRows;

        switch (targetStatus) {

            case ACCEPTED -> {
                requireRole(role, UserRole.RESTAURANT);
                requireOwner(actorId, order.getRestaurantId());

                updatedRows = orderRepository.acceptPaidOrder(
                        orderId, actorId);
            }

            case READY -> {
                requireRole(role, UserRole.RESTAURANT);
                requireOwner(actorId, order.getRestaurantId());

                updatedRows = orderRepository.markOrderReady(
                        orderId, actorId);
            }

            case PICKED_UP -> {
                requireRole(role, UserRole.RIDER);
                requireOwner(actorId, order.getRiderId());

                updatedRows = orderRepository.markOrderPickedUp(
                        orderId, actorId);
            }

            case DELIVERED -> {
                requireRole(role, UserRole.RIDER);
                requireOwner(actorId, order.getRiderId());

                updatedRows = orderRepository.markOrderDelivered(
                        orderId, actorId);

                if (updatedRows == 1) {
                    releaseRiderCapacity(order.getRiderId());
                }
            }

            case CANCELLED -> {
                requireRole(role, UserRole.CUSTOMER);
                requireOwner(actorId, order.getCustomerId());

                updatedRows = orderRepository.cancelPlacedOrder(
                        orderId, actorId);
            }

            default -> throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Unsupported order status transition");
        }

        if (updatedRows != 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Order status transition is not allowed");
        }

        jdbcTemplate.update(
                """
                INSERT INTO order_status_history
                    (order_id, from_status, to_status)
                VALUES (?, ?, ?)
                """,
                orderId,
                previousStatus.name(),
                targetStatus.name()
        );

        // READY order enters the transactional dispatch outbox.
        if (targetStatus == OrderStatus.READY) {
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

        return new UpdateOrderStatusResponse(
                orderId,
                targetStatus.name()
        );
    }

    /**
     * Releases one active order slot after successful delivery.
     * This executes inside the same transaction as the order update.
     */
    private void releaseRiderCapacity(UUID riderId) {

        int updatedRows = jdbcTemplate.update(
                """
                UPDATE riders
                SET active_orders = active_orders - 1,
                    is_available =
                        (active_orders - 1 + reserved_orders < capacity)
                WHERE id = ?
                  AND active_orders > 0
                """,
                riderId
        );

        if (updatedRows != 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Rider active-order capacity could not be released");
        }
    }

    private void requireRole(UserRole actual, UserRole expected) {
        if (actual != expected) {
            throw new AccessDeniedException(
                    "You are not allowed to perform this transition");
        }
    }

    private void requireOwner(UUID actual, UUID expected) {
        if (expected == null || !actual.equals(expected)) {
            throw new AccessDeniedException(
                    "You do not own this order");
        }
    }
}
