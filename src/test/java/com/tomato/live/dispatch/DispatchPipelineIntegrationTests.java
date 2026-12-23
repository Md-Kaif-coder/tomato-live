
package com.tomato.live.dispatch;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import com.tomato.live.dispatch.service.DispatchOutboxPublisher;
import com.tomato.live.dispatch.service.DispatchStreamConsumer;
import com.tomato.live.rider.service.RiderLocationService;

@SpringBootTest(properties = {
        "app.dispatch.stream=dispatch:orders:pipeline-test",
        "app.dispatch.group=dispatch-workers-pipeline-test",
        "app.dispatch.workers-enabled=false",
        "app.dispatch.pending-idle-ms=100",
        "app.dispatch.consumer-poll-ms=60000",
        "app.dispatch.outbox-poll-ms=60000"
})
class DispatchPipelineIntegrationTests {

    private static final String TEST_STREAM =
            "dispatch:orders:pipeline-test";

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private DispatchOutboxPublisher publisher;

    @Autowired
    private DispatchStreamConsumer consumer;

    private UUID customerId;
    private UUID restaurantId;
    private UUID riderId;
    private UUID orderId;

    @BeforeEach
    void setup() {

        customerId = createUser("CUSTOMER");
        restaurantId = createUser("RESTAURANT");
        riderId = createUser("RIDER");

        jdbc.update("""
                INSERT INTO restaurants(id, name, lat, lng)
                VALUES (?, 'Pipeline Restaurant', 28.6100, 77.2100)
                """, restaurantId);

        jdbc.update("""
                INSERT INTO riders(
                    id, capacity, active_orders, reserved_orders,
                    is_available, lat, lng
                )
                VALUES (?, 2, 0, 0, TRUE, 28.6100, 77.2110)
                """, riderId);

        redis.opsForGeo().add(
                RiderLocationService.RIDER_GEO_KEY,
                new Point(77.2110, 28.6100),
                riderId.toString()
        );

        redis.opsForZSet().add(
                RiderLocationService.RIDER_LAST_SEEN_KEY,
                riderId.toString(),
                System.currentTimeMillis()
        );
    }

    private UUID createUser(String role) {

        UUID id = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO users(id, email, password_hash, name, role)
                VALUES (?, ?, 'test-hash', 'Pipeline Test', ?)
                """,
                id,
                id + "@pipeline-test.com",
                role
        );

        return id;
    }

    @AfterEach
    void cleanup() {

        if (orderId != null) {

            jdbc.update(
                    "DELETE FROM dispatch_offers WHERE order_id = ?",
                    orderId
            );

            jdbc.update(
                    "DELETE FROM dispatch_outbox WHERE order_id = ?",
                    orderId
            );

            jdbc.update(
                    "DELETE FROM orders WHERE id = ?",
                    orderId
            );
        }

        if (riderId != null) {

            // Remove every dependent offer before deleting rider.
            jdbc.update(
                    "DELETE FROM dispatch_offers WHERE rider_id = ?",
                    riderId
            );

            redis.opsForGeo().remove(
                    RiderLocationService.RIDER_GEO_KEY,
                    riderId.toString()
            );

            redis.opsForZSet().remove(
                    RiderLocationService.RIDER_LAST_SEEN_KEY,
                    riderId.toString()
            );

            jdbc.update(
                    "DELETE FROM riders WHERE id = ?",
                    riderId
            );
        }

        if (restaurantId != null) {
            jdbc.update(
                    "DELETE FROM restaurants WHERE id = ?",
                    restaurantId
            );
        }

        if (customerId != null
                && restaurantId != null
                && riderId != null) {

            jdbc.update(
                    "DELETE FROM users WHERE id IN (?, ?, ?)",
                    customerId,
                    restaurantId,
                    riderId
            );
        }

        redis.delete(TEST_STREAM);
    }

    @Test
    void shouldPublishOutboxEventAndCreateRiderOfferThroughConsumer() {

        orderId = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO orders(
                    id, customer_id, restaurant_id, status,
                    payment_status, total, delivery_lat, delivery_lng
                )
                VALUES (?, ?, ?, 'READY', 'PAID', 250.00, 28.60, 77.20)
                """,
                orderId,
                customerId,
                restaurantId
        );

        jdbc.update("""
                INSERT INTO dispatch_outbox(order_id, event_type)
                VALUES (?, 'ORDER_READY')
                """, orderId);

        // Step 1: Publish pending outbox event to Redis Stream.
        publisher.publishPendingEvents();

        String outboxStatus = jdbc.queryForObject("""
                SELECT status
                FROM dispatch_outbox
                WHERE order_id = ?
                  AND event_type = 'ORDER_READY'
                """,
                String.class,
                orderId
        );

        assertEquals(
                "PUBLISHED",
                outboxStatus,
                "Outbox event was not published to Redis Stream"
        );

        // Step 2: Consume Redis Stream event manually.
        consumer.consumeMessages();

        // Step 3: Verify that dispatch created exactly one pending offer.
        Integer offerCount = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM dispatch_offers
                WHERE order_id = ?
                  AND rider_id = ?
                  AND status = 'PENDING'
                """,
                Integer.class,
                orderId,
                riderId
        );

        assertEquals(
                1,
                offerCount,
                "Stream consumer did not create the rider offer"
        );

        // Step 4: Verify rider capacity reservation.
        Integer reserved = jdbc.queryForObject("""
                SELECT reserved_orders
                FROM riders
                WHERE id = ?
                """,
                Integer.class,
                riderId
        );

        assertEquals(
                1,
                reserved,
                "Rider reservation was not created by dispatch"
        );
    }
}
