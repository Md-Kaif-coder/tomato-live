
package com.tomato.live.dispatch;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Range;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import com.tomato.live.dispatch.service.DispatchOutboxPublisher;
import com.tomato.live.dispatch.service.DispatchStreamConsumer;
import com.tomato.live.rider.service.RiderLocationService;

@SpringBootTest(properties = {
        "app.dispatch.stream=dispatch:orders:recovery-test",
        "app.dispatch.group=dispatch-workers-recovery-test",
        "app.dispatch.pending-idle-ms=100",
        "app.dispatch.consumer-poll-ms=60000",
        "app.dispatch.outbox-poll-ms=60000",
        "app.dispatch.workers-enabled=false"
})
class DispatchRecoveryIntegrationTests {

    private static final String STREAM =
            "dispatch:orders:recovery-test";

    private static final String GROUP =
            "dispatch-workers-recovery-test";

    private static final String CRASHED_CONSUMER =
            "crashed-consumer-A";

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
                VALUES (?, 'Recovery Restaurant', 28.6100, 77.2100)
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
                VALUES (?, ?, 'test-hash', 'Recovery Test', ?)
                """,
                id,
                id + "@recovery-test.com",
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

            // Remove every offer referencing this rider.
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

        if (customerId != null) {
            jdbc.update(
                    "DELETE FROM users WHERE id = ?",
                    customerId
            );
        }

        if (restaurantId != null) {
            jdbc.update(
                    "DELETE FROM users WHERE id = ?",
                    restaurantId
            );
        }

        if (riderId != null) {
            jdbc.update(
                    "DELETE FROM users WHERE id = ?",
                    riderId
            );
        }

        redis.delete(STREAM);
    }

    @Test
    void shouldRecoverAbandonedMessageAndDispatchExactlyOnce()
            throws InterruptedException {

        orderId = UUID.randomUUID();

        // 1. Create a READY and PAID order.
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

        // 2. Insert the outbox event.
        jdbc.update("""
                INSERT INTO dispatch_outbox(order_id, event_type)
                VALUES (?, 'ORDER_READY')
                """, orderId);

        // 3. Publish event to Redis Stream.
        publisher.publishPendingEvents();

        Integer attempts = jdbc.queryForObject("""
                SELECT attempts
                FROM dispatch_outbox
                WHERE order_id = ?
                  AND event_type = 'ORDER_READY'
                """,
                Integer.class,
                orderId
        );

        assertEquals(
                1,
                attempts,
                "Outbox event should be published exactly once"
        );

        String outboxStatus = jdbc.queryForObject("""
                SELECT status
                FROM dispatch_outbox
                WHERE order_id = ?
                """,
                String.class,
                orderId
        );

        assertEquals("PUBLISHED", outboxStatus);

        // 4. Read messages as a crashed consumer.
        // Skip and acknowledge only the initialization marker.
        MapRecord<String, Object, Object> abandonedMessage = null;

        for (int i = 0; i < 5; i++) {

            List<MapRecord<String, Object, Object>> records =
                    redis.opsForStream().read(
                            Consumer.from(GROUP, CRASHED_CONSUMER),
                            StreamReadOptions.empty().count(1),
                            StreamOffset.create(
                                    STREAM,
                                    ReadOffset.lastConsumed()
                            )
                    );

            if (records == null || records.isEmpty()) {
                break;
            }

            MapRecord<String, Object, Object> record =
                    records.get(0);

            String eventType = String.valueOf(
                    record.getValue().get("eventType")
            );

            if ("__INIT__".equals(eventType)) {

                redis.opsForStream().acknowledge(
                        STREAM,
                        GROUP,
                        record.getId()
                );

                continue;
            }

            if ("ORDER_READY".equals(eventType)) {
                abandonedMessage = record;
                break;
            }

            fail("Unexpected Redis Stream event: " + eventType);
        }

        assertNotNull(
                abandonedMessage,
                "Crashed consumer did not receive ORDER_READY"
        );

        assertEquals(
                orderId.toString(),
                String.valueOf(
                        abandonedMessage.getValue().get("orderId")
                )
        );

        // 5. Verify message is actually pending under crashed consumer.
        PendingMessages pendingBeforeRecovery =
                redis.opsForStream().pending(
                        STREAM,
                        GROUP,
                        Range.unbounded(),
                        10
                );

        assertNotNull(pendingBeforeRecovery);

        assertEquals(
                1,
                pendingBeforeRecovery.size(),
                "ORDER_READY should remain pending after consumer crash"
        );

        assertEquals(
                CRASHED_CONSUMER,
                pendingBeforeRecovery.iterator().next().getConsumerName()
        );

        // 6. Wait until the pending message is eligible for claiming.
        Thread.sleep(350);

        // 7. Application consumer must reclaim and process it.
        consumer.consumeMessages();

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
                "Recovered message did not create exactly one offer"
        );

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
                "Rider reservation should happen exactly once"
        );

        // 8. Verify pending message was acknowledged.
        PendingMessages pendingAfterRecovery =
                redis.opsForStream().pending(
                        STREAM,
                        GROUP,
                        Range.unbounded(),
                        10
                );

        assertTrue(
                pendingAfterRecovery.isEmpty(),
                "Recovered message should be acknowledged"
        );

        // 9. Reprocessing must not create another offer.
        consumer.consumeMessages();

        Integer finalOfferCount = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM dispatch_offers
                WHERE order_id = ?
                  AND rider_id = ?
                """,
                Integer.class,
                orderId,
                riderId
        );

        assertEquals(
                1,
                finalOfferCount,
                "Duplicate processing created another offer"
        );

        Integer finalReserved = jdbc.queryForObject("""
                SELECT reserved_orders
                FROM riders
                WHERE id = ?
                """,
                Integer.class,
                riderId
        );

        assertEquals(
                1,
                finalReserved,
                "Duplicate processing changed rider reservation"
        );
    }
}
