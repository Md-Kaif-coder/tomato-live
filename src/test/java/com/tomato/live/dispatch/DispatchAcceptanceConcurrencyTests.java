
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
import org.springframework.web.server.ResponseStatusException;

import com.tomato.live.dispatch.service.DispatchRetryScheduler;
import com.tomato.live.dispatch.service.DispatchService;
import com.tomato.live.dispatch.service.OfferService;
import com.tomato.live.rider.service.RiderLocationService;

@SpringBootTest(properties = {
        "app.dispatch.workers-enabled=false",
        "app.dispatch.consumer-poll-ms=60000",
        "app.dispatch.outbox-poll-ms=60000",
        "app.dispatch.pending-idle-ms=100"
})
class DispatchAcceptanceConcurrencyTests {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private DispatchService dispatchService;

    @Autowired
    private OfferService offerService;

    @Autowired
    private DispatchRetryScheduler retryScheduler;

    private UUID customerId;
    private UUID restaurantId;
    private UUID riderId;
    private UUID orderId;

    @BeforeEach
    void setUp() {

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

        orderId = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO orders(
                    id, customer_id, restaurant_id, status,
                    payment_status, total, delivery_lat, delivery_lng
                )
                VALUES (?, ?, ?, 'READY', 'PAID', 498.00, 28.60, 77.20)
                """, orderId, customerId, restaurantId);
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

    @AfterEach
    void cleanUp() {

        if (orderId != null) {

            jdbc.update(
                    "DELETE FROM dispatch_outbox WHERE order_id = ?",
                    orderId
            );

            jdbc.update(
                    "DELETE FROM dispatch_offers WHERE order_id = ?",
                    orderId
            );

            jdbc.update(
                    "DELETE FROM orders WHERE id = ?",
                    orderId
            );
        }

        if (riderId != null) {

            // Delete all offers referencing this rider first.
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
    }

    private UUID createOffer() {

        UUID offerId = dispatchService.dispatchOrder(orderId);

        assertNotNull(
                offerId,
                "Dispatch should create an offer"
        );

        return offerId;
    }

    private boolean tryAccept(UUID offerId) {

        try {
            offerService.acceptOffer(riderId, offerId);
            return true;

        } catch (ResponseStatusException expectedConflict) {
            return false;
        }
    }

    @Test
    void parallelAcceptanceOfSameOfferMustSucceedOnlyOnce()
            throws Exception {

        UUID offerId = createOffer();

        int workers = 20;

        ExecutorService executor =
                Executors.newFixedThreadPool(workers);

        CountDownLatch ready = new CountDownLatch(workers);
        CountDownLatch start = new CountDownLatch(1);

        try {

            List<Future<Boolean>> results = new ArrayList<>();

            for (int i = 0; i < workers; i++) {

                results.add(executor.submit(() -> {

                    ready.countDown();

                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                                "Workers did not start in time"
                        );
                    }

                    return tryAccept(offerId);
                }));
            }

            assertTrue(
                    ready.await(10, TimeUnit.SECONDS),
                    "All workers should be ready"
            );

            start.countDown();

            int successes = 0;

            for (Future<Boolean> result : results) {
                if (result.get(20, TimeUnit.SECONDS)) {
                    successes++;
                }
            }

            assertEquals(
                    1,
                    successes,
                    "Exactly one parallel acceptance must succeed"
            );

            assertEquals(
                    "ACCEPTED",
                    jdbc.queryForObject(
                            "SELECT status FROM dispatch_offers WHERE id = ?",
                            String.class,
                            offerId
                    )
            );

            assertEquals(
                    riderId,
                    jdbc.queryForObject(
                            "SELECT rider_id FROM orders WHERE id = ?",
                            UUID.class,
                            orderId
                    )
            );

            assertEquals(
                    1,
                    jdbc.queryForObject(
                            "SELECT active_orders FROM riders WHERE id = ?",
                            Integer.class,
                            riderId
                    )
            );

            assertEquals(
                    0,
                    jdbc.queryForObject(
                            "SELECT reserved_orders FROM riders WHERE id = ?",
                            Integer.class,
                            riderId
                    )
            );

        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void acceptanceAndExpiryRaceMustKeepReservationConsistent()
            throws Exception {

        UUID offerId = createOffer();

        // Expire the offer while respecting the database CHECK constraint.
        jdbc.update("""
                UPDATE dispatch_offers
                SET created_at = NOW() - INTERVAL '31 seconds',
                    expires_at = NOW() - INTERVAL '1 second'
                WHERE id = ?
                """, offerId);

        ExecutorService executor =
                Executors.newFixedThreadPool(2);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try {

            Future<Boolean> acceptance = executor.submit(() -> {

                ready.countDown();

                if (!start.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException(
                            "Acceptance did not start in time"
                    );
                }

                return tryAccept(offerId);
            });

            Future<?> expiry = executor.submit(() -> {

                ready.countDown();

                try {

                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                                "Expiry did not start in time"
                        );
                    }

                    // Explicitly invoke expiry; background workers are disabled.
                    retryScheduler.expirePendingOffers();

                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(exception);
                }
            });

            assertTrue(
                    ready.await(10, TimeUnit.SECONDS),
                    "Both operations should be ready"
            );

            start.countDown();

            boolean accepted =
                    acceptance.get(20, TimeUnit.SECONDS);

            expiry.get(20, TimeUnit.SECONDS);

            assertFalse(
                    accepted,
                    "An expired offer must not be accepted"
            );

            assertEquals(
                    "EXPIRED",
                    jdbc.queryForObject(
                            "SELECT status FROM dispatch_offers WHERE id = ?",
                            String.class,
                            offerId
                    )
            );

            assertNull(
                    jdbc.queryForObject(
                            "SELECT rider_id FROM orders WHERE id = ?",
                            UUID.class,
                            orderId
                    )
            );

            assertEquals(
                    0,
                    jdbc.queryForObject(
                            "SELECT reserved_orders FROM riders WHERE id = ?",
                            Integer.class,
                            riderId
                    )
            );

            assertEquals(
                    0,
                    jdbc.queryForObject(
                            "SELECT active_orders FROM riders WHERE id = ?",
                            Integer.class,
                            riderId
                    )
            );

        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}
