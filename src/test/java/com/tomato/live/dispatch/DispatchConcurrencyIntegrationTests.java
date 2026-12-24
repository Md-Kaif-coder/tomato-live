
package com.tomato.live.dispatch;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;

import com.tomato.live.dispatch.service.DispatchService;
import com.tomato.live.rider.service.RiderLocationService;

@SpringBootTest(properties = {
        "app.dispatch.workers-enabled=false"
})
class DispatchConcurrencyIntegrationTests {

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    DispatchService dispatchService;

    UUID customerId;
    UUID restaurantId;
    UUID riderId;

    final List<UUID> orderIds = new ArrayList<>();

    @BeforeEach
    void setup() {

        customerId = createUser("CUSTOMER");
        restaurantId = createUser("RESTAURANT");
        riderId = createUser("RIDER");

        jdbc.update("""
                INSERT INTO restaurants(id, name, lat, lng)
                VALUES (?, 'Concurrency Restaurant', 28.6100, 77.2100)
                """, restaurantId);

        jdbc.update("""
                INSERT INTO riders(
                    id, capacity, active_orders, reserved_orders,
                    is_available, lat, lng, last_location_at
                )
                VALUES (
                    ?, 1, 0, 0, TRUE, 28.6100, 77.2110, NOW()
                )
                """, riderId);

        long now = System.currentTimeMillis();

        redis.opsForGeo().add(
                RiderLocationService.RIDER_GEO_KEY,
                new Point(77.2110, 28.6100),
                riderId.toString()
        );

        redis.opsForZSet().add(
                RiderLocationService.RIDER_LAST_SEEN_KEY,
                riderId.toString(),
                now
        );

        // Verify test rider exists in PostgreSQL.
        Integer riderExists = jdbc.queryForObject(
                """
                SELECT COUNT(*)
                FROM riders
                WHERE id = ?
                  AND last_location_at IS NOT NULL
                """,
                Integer.class,
                riderId
        );

        assertEquals(
                1,
                riderExists,
                "Test rider must exist with a location timestamp"
        );

        // Verify rider last-seen entry exists in Redis.
        Double lastSeen = redis.opsForZSet().score(
                RiderLocationService.RIDER_LAST_SEEN_KEY,
                riderId.toString()
        );

        assertNotNull(
                lastSeen,
                "Rider must exist in Redis last-seen ZSET"
        );

        // Verify rider GEO entry exists.
        var geoPositions = redis.opsForGeo().position(
                RiderLocationService.RIDER_GEO_KEY,
                riderId.toString()
        );

        assertNotNull(geoPositions);
        assertFalse(geoPositions.isEmpty());
        assertNotNull(
                geoPositions.get(0),
                "Rider must exist in Redis GEO"
        );
    }

    private UUID createUser(String role) {

        UUID id = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO users(id, email, password_hash, name, role)
                VALUES (?, ?, 'test-hash', 'Concurrency Test', ?)
                """,
                id,
                id + "@concurrency-test.com",
                role
        );

        return id;
    }

    private UUID createReadyOrder() {

        UUID id = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO orders(
                    id, customer_id, restaurant_id, status,
                    payment_status, total, delivery_lat, delivery_lng
                )
                VALUES (?, ?, ?, 'READY', 'PAID', 100.00, 28.60, 77.20)
                """,
                id,
                customerId,
                restaurantId
        );

        orderIds.add(id);

        return id;
    }

    @AfterEach
    void cleanup() {

        // Delete offers and outbox entries for test orders first.
        for (UUID orderId : orderIds) {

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

            // Safety cleanup for offers referencing this rider.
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

        orderIds.clear();
    }

    @Test
    void parallelDispatchMustNotExceedRiderCapacity()
            throws Exception {

        UUID order1 = createReadyOrder();
        UUID order2 = createReadyOrder();

        int workers = 20;

        ExecutorService executor =
                Executors.newFixedThreadPool(workers);

        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);

        try {

            List<Future<UUID>> futures = new ArrayList<>();

            for (int i = 0; i < workers; i++) {

                final UUID orderId =
                        i % 2 == 0 ? order1 : order2;

                futures.add(executor.submit(() -> {

                    ready.countDown();

                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                                "Dispatch start timed out"
                        );
                    }

                    return dispatchService.dispatchOrder(orderId);
                }));
            }

            assertTrue(
                    ready.await(10, TimeUnit.SECONDS),
                    "Workers did not become ready"
            );

            start.countDown();

            int successfulOffers = 0;

            for (Future<UUID> future : futures) {

                if (future.get() != null) {
                    successfulOffers++;
                }
            }

            Integer totalOffers = jdbc.queryForObject("""
                    SELECT COUNT(*)
                    FROM dispatch_offers
                    WHERE rider_id = ?
                      AND status = 'PENDING'
                    """,
                    Integer.class,
                    riderId
            );

            Integer reserved = jdbc.queryForObject("""
                    SELECT reserved_orders
                    FROM riders
                    WHERE id = ?
                    """,
                    Integer.class,
                    riderId
            );

            Integer active = jdbc.queryForObject("""
                    SELECT active_orders
                    FROM riders
                    WHERE id = ?
                    """,
                    Integer.class,
                    riderId
            );

            assertEquals(
                    1,
                    successfulOffers,
                    "Only one order should reserve the rider"
            );

            assertEquals(
                    1,
                    totalOffers,
                    "Exactly one pending offer should exist"
            );

            assertEquals(1, reserved);
            assertEquals(0, active);

            assertTrue(
                    reserved + active <= 1,
                    "Rider capacity must never be exceeded"
            );

        } finally {

            start.countDown();
            executor.shutdownNow();

            assertTrue(
                    executor.awaitTermination(10, TimeUnit.SECONDS),
                    "Dispatch workers did not terminate"
            );
        }
    }

    @Test
    void parallelRequestsForSameOrderMustCreateOnlyOneOffer()
            throws Exception {

        UUID orderId = createReadyOrder();

        int workers = 20;

        ExecutorService executor =
                Executors.newFixedThreadPool(workers);

        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);

        try {

            List<Future<UUID>> futures = new ArrayList<>();

            for (int i = 0; i < workers; i++) {

                futures.add(executor.submit(() -> {

                    ready.countDown();

                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                                "Dispatch start timed out"
                        );
                    }

                    return dispatchService.dispatchOrder(orderId);
                }));
            }

            assertTrue(
                    ready.await(10, TimeUnit.SECONDS),
                    "Workers did not become ready"
            );

            start.countDown();

            int successfulOffers = 0;

            for (Future<UUID> future : futures) {

                if (future.get() != null) {
                    successfulOffers++;
                }
            }

            Integer count = jdbc.queryForObject("""
                    SELECT COUNT(*)
                    FROM dispatch_offers
                    WHERE order_id = ?
                    """,
                    Integer.class,
                    orderId
            );

            assertEquals(
                    1,
                    successfulOffers,
                    "Only one concurrent request should create an offer"
            );

            assertEquals(
                    1,
                    count,
                    "An order must never have duplicate offers"
            );

        } finally {

            start.countDown();
            executor.shutdownNow();

            assertTrue(
                    executor.awaitTermination(10, TimeUnit.SECONDS),
                    "Dispatch workers did not terminate"
            );
        }
    }
}
