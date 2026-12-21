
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

        return new UpdateOrderStatusResponse(
                orderId,
                targetStatus.name()
        );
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
