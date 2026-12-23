
package com.tomato.live.dispatch;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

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

@SpringBootTest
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
                    is_available, lat, lng
                )
                VALUES (?, 1, 0, 0, TRUE, 28.6100, 77.2110)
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

    UUID createUser(String role) {
        UUID id = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO users(id, email, password_hash, name, role)
                VALUES (?, ?, 'test-hash', 'Concurrency Test', ?)
                """, id, id + "@concurrency-test.com", role);

        return id;
    }

    UUID createReadyOrder() {
        UUID id = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO orders(
                    id, customer_id, restaurant_id, status,
                    payment_status, total, delivery_lat, delivery_lng
                )
                VALUES (?, ?, ?, 'READY', 'PAID', 100.00, 28.60, 77.20)
                """, id, customerId, restaurantId);

        orderIds.add(id);
        return id;
    }

    @AfterEach
    void cleanup() {
        for (UUID orderId : orderIds) {
            jdbc.update(
                    "DELETE FROM dispatch_outbox WHERE order_id = ?",
                    orderId);
            jdbc.update(
                    "DELETE FROM dispatch_offers WHERE order_id = ?",
                    orderId);
            jdbc.update(
                    "DELETE FROM orders WHERE id = ?",
                    orderId);
        }

        redis.opsForGeo().remove(
                RiderLocationService.RIDER_GEO_KEY,
                riderId.toString());

        redis.opsForZSet().remove(
                RiderLocationService.RIDER_LAST_SEEN_KEY,
                riderId.toString());

        jdbc.update("DELETE FROM riders WHERE id = ?", riderId);
        jdbc.update("DELETE FROM restaurants WHERE id = ?", restaurantId);

        jdbc.update("DELETE FROM users WHERE id IN (?, ?, ?)",
                customerId, restaurantId, riderId);
    }

    @Test
    void parallelDispatchMustNotExceedRiderCapacity() throws Exception {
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
                final UUID orderId = i % 2 == 0 ? order1 : order2;

                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return dispatchService.dispatchOrder(orderId);
                }));
            }

            ready.await();
            start.countDown();

            int successfulOffers = 0;

            for (Future<UUID> future : futures) {
                if (future.get() != null) {
                    successfulOffers++;
                }
            }

            Integer totalOffers = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM dispatch_offers
                    WHERE rider_id = ? AND status = 'PENDING'
                    """, Integer.class, riderId);

            Integer reserved = jdbc.queryForObject("""
                    SELECT reserved_orders FROM riders WHERE id = ?
                    """, Integer.class, riderId);

            Integer active = jdbc.queryForObject("""
                    SELECT active_orders FROM riders WHERE id = ?
                    """, Integer.class, riderId);

            assertEquals(1, successfulOffers);
            assertEquals(1, totalOffers);
            assertEquals(1, reserved);
            assertEquals(0, active);
            assertTrue(reserved + active <= 1);

        } finally {
            executor.shutdownNow();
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
                    start.await();
                    return dispatchService.dispatchOrder(orderId);
                }));
            }

            ready.await();
            start.countDown();

            int successfulOffers = 0;

            for (Future<UUID> future : futures) {
                if (future.get() != null) {
                    successfulOffers++;
                }
            }

            Integer count = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM dispatch_offers
                    WHERE order_id = ?
                    """, Integer.class, orderId);

            assertEquals(1, successfulOffers);
            assertEquals(1, count);

        } finally {
            executor.shutdownNow();
        }
    }
}
