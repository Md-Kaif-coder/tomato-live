
package com.tomato.live.order.service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.PreparedStatement;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import com.tomato.live.order.dto.CreateOrderRequest;
import com.tomato.live.order.dto.CreateOrderResponse;
import com.tomato.live.order.entity.Order;
import com.tomato.live.order.entity.OrderItem;
import com.tomato.live.order.repository.OrderItemRepository;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.restaurant.repository.RestaurantRepository;

@Service
public class OrderCreationService {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final OrderRepository orderRepository;
    private final OrderItemRepository orderItemRepository;
    private final RestaurantRepository restaurantRepository;

    public OrderCreationService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            OrderRepository orderRepository,
            OrderItemRepository orderItemRepository,
            RestaurantRepository restaurantRepository) {

        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.orderRepository = orderRepository;
        this.orderItemRepository = orderItemRepository;
        this.restaurantRepository = restaurantRepository;
    }

    @Transactional
    public CreateOrderResponse createOrder(
            UUID customerId,
            String idempotencyKey,
            CreateOrderRequest request) {

        if (idempotencyKey == null || idempotencyKey.isBlank()
                || idempotencyKey.length() > 100) {
            throw new IllegalArgumentException(
                    "Idempotency-Key must contain 1 to 100 characters");
        }

        String requestHash = calculateRequestHash(request);

        acquireLock(customerId + ":" + idempotencyKey);

        List<UUID> existingOrders = jdbcTemplate.query(
                """
                SELECT order_id
                FROM idempotency_keys
                WHERE customer_id = ? AND idem_key = ?
                """,
                (rs, rowNum) -> rs.getObject("order_id", UUID.class),
                customerId,
                idempotencyKey
        );

        if (!existingOrders.isEmpty()) {
            UUID existingOrderId = existingOrders.get(0);

            String existingHash = jdbcTemplate.queryForObject(
                    """
                    SELECT request_hash
                    FROM idempotency_keys
                    WHERE customer_id = ? AND idem_key = ?
                    """,
                    String.class,
                    customerId,
                    idempotencyKey
            );

            if (!requestHash.equals(existingHash)) {
                throw new IdempotencyConflictException(
                        "Idempotency key was already used with a different request");
            }

            Order existingOrder = orderRepository.findById(existingOrderId)
                    .orElseThrow(() -> new IllegalStateException(
                            "Idempotent order record is inconsistent"));

            return toResponse(existingOrder);
        }

        if (!restaurantRepository.existsById(request.restaurantId())) {
            throw new IllegalArgumentException("Restaurant does not exist");
        }

        BigDecimal total = request.items().stream()
                .map(item -> item.unit_price()
                        .multiply(BigDecimal.valueOf(item.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, java.math.RoundingMode.UNNECESSARY);

        UUID orderId = UUID.randomUUID();

        Order order = new Order(
                orderId,
                customerId,
                request.restaurantId(),
                total,
                request.deliveryLat(),
                request.deliveryLng()
        );

        orderRepository.saveAndFlush(order);

        jdbcTemplate.update(
        """
        INSERT INTO order_status_history
            (order_id, from_status, to_status)
        VALUES (?, NULL, 'PLACED')
        """,
        orderId
);

        List<OrderItem> items = request.items().stream()
                .map(item -> new OrderItem(
                        UUID.randomUUID(),
                        orderId,
                        item.name(),
                        item.quantity(),
                        item.unit_price()
                ))
                .toList();

        orderItemRepository.saveAll(items);

        jdbcTemplate.update(
                """
                INSERT INTO idempotency_keys
                    (customer_id, idem_key, request_hash, order_id)
                VALUES (?, ?, ?, ?)
                """,
                customerId,
                idempotencyKey,
                requestHash,
                orderId
        );

        return toResponse(order);
    }

    private void acquireLock(String lockKey) {
        jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
                statement.setString(1, lockKey);
                statement.execute();
            }
            return null;
        });
    }

private String calculateRequestHash(CreateOrderRequest request) {
    try {
        String canonical = objectMapper.writeValueAsString(request);

        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(canonical.getBytes(StandardCharsets.UTF_8));

        return HexFormat.of().formatHex(digest);

    } catch (JacksonException | NoSuchAlgorithmException ex) {
        throw new IllegalStateException(
                "Could not calculate request hash", ex);
    }
}

    private CreateOrderResponse toResponse(Order order) {
        return new CreateOrderResponse(
                order.getId(),
                order.getStatus().name(),
                order.getTotal()
        );
    }
}
