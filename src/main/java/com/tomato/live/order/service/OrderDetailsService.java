
package com.tomato.live.order.service;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.tomato.live.order.dto.OrderDetailsResponse;
import com.tomato.live.order.entity.Order;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.user.entity.UserRole;

@Service
public class OrderDetailsService {

    private final OrderRepository orderRepository;

    public OrderDetailsService(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    @Transactional(readOnly = true)
    public OrderDetailsResponse getOrder(
            UUID orderId,
            UUID actorId,
            UserRole role) {

        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Order not found"));

        boolean authorized = switch (role) {
            case ADMIN -> true;
            case CUSTOMER -> actorId.equals(order.getCustomerId());
            case RESTAURANT -> actorId.equals(order.getRestaurantId());
            case RIDER -> actorId.equals(order.getRiderId());
        };

        if (!authorized) {
            throw new AccessDeniedException(
                    "You cannot access this order");
        }

        return new OrderDetailsResponse(
                order.getId(),
                order.getStatus().name(),
                order.getTotal()
        );
    }
}
