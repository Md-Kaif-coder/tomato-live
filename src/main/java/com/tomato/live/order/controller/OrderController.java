
package com.tomato.live.order.controller;

import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.tomato.live.order.dto.CreateOrderRequest;
import com.tomato.live.order.dto.CreateOrderResponse;
import com.tomato.live.order.dto.OrderDetailsResponse;
import com.tomato.live.order.dto.UpdateOrderStatusRequest;
import com.tomato.live.order.dto.UpdateOrderStatusResponse;
import com.tomato.live.order.service.OrderCreationService;
import com.tomato.live.order.service.OrderDetailsService;
import com.tomato.live.order.service.OrderStatusService;
import com.tomato.live.user.entity.UserRole;

@RestController
@RequestMapping("/api/orders")
public class OrderController {

    private final OrderCreationService orderCreationService;
    private final OrderStatusService orderStatusService;
    private final OrderDetailsService orderDetailsService;

    public OrderController(
            OrderCreationService orderCreationService,
            OrderStatusService orderStatusService,
            OrderDetailsService orderDetailsService) {

        this.orderCreationService = orderCreationService;
        this.orderStatusService = orderStatusService;
        this.orderDetailsService = orderDetailsService;
    }

    @PostMapping
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<CreateOrderResponse> createOrder(
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request) {

        UUID customerId = UUID.fromString(jwt.getSubject());

        CreateOrderResponse response =
                orderCreationService.createOrder(
                        customerId,
                        idempotencyKey,
                        request
                );

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(response);
    }

    @PostMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('CUSTOMER','RESTAURANT','RIDER')")
    public ResponseEntity<UpdateOrderStatusResponse> updateStatus(
            @PathVariable UUID id,
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody UpdateOrderStatusRequest request) {

        UUID actorId = UUID.fromString(jwt.getSubject());
        UserRole role = UserRole.valueOf(
                jwt.getClaimAsString("role"));

        UpdateOrderStatusResponse response =
                orderStatusService.updateStatus(
                        id, actorId, role, request.status());

        return ResponseEntity.ok(response);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('CUSTOMER','RESTAURANT','RIDER','ADMIN')")
    public ResponseEntity<OrderDetailsResponse> getOrder(
            @PathVariable UUID id,
            @AuthenticationPrincipal Jwt jwt) {

        UUID actorId = UUID.fromString(jwt.getSubject());
        UserRole role = UserRole.valueOf(
                jwt.getClaimAsString("role"));

        return ResponseEntity.ok(
                orderDetailsService.getOrder(id, actorId, role));
    }
}
