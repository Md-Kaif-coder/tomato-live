
package com.tomato.live.dispatch;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.tomato.live.dispatch.service.DispatchService;
import com.tomato.live.rider.service.RiderLocationService;

@SpringBootTest(properties = {
        "app.dispatch.workers-enabled=false"
})
class DispatchLoadSimulationTests {

    private static final int RIDER_COUNT = 100;
    private static final int ORDER_COUNT = 300;
    private static final int RIDER_CAPACITY = 2;
    private static final int WORKER_COUNT = 30;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private DispatchService dispatchService;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private UUID customerId;
    private UUID restaurantId;

    private final List<UUID> riderIds = new ArrayList<>();
    private final List<UUID> orderIds = new ArrayList<>();

    @BeforeEach
    void setup() {

        customerId = createUser("CUSTOMER");
        restaurantId = createUser("RESTAURANT");

        jdbc.update("""
                INSERT INTO restaurants(id, name, lat, lng)
                VALUES (?, 'Load Test Restaurant', 28.6100, 77.2100)
                """, restaurantId);

        for (int i = 0; i < RIDER_COUNT; i++) {

            UUID riderId = createUser("RIDER");
            riderIds.add(riderId);

            double longitude = 77.2100 + (i * 0.00001);

            jdbc.update("""
                    INSERT INTO riders(
                        id, capacity, active_orders, reserved_orders,
                        is_available, lat, lng
                    )
                    VALUES (?, ?, 0, 0, TRUE, 28.6100, ?)
                    """, riderId, RIDER_CAPACITY, longitude);

            redis.opsForGeo().add(
                    RiderLocationService.RIDER_GEO_KEY,
                    new Point(longitude, 28.6100),
                    riderId.toString()
            );

            redis.opsForZSet().add(
                    RiderLocationService.RIDER_LAST_SEEN_KEY,
                    riderId.toString(),
                    System.currentTimeMillis()
            );
        }
    }

    private UUID createUser(String role) {

        UUID id = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO users(id, email, password_hash, name, role)
                VALUES (?, ?, 'load-test-hash', 'Load Test User', ?)
                """, id, id + "@load-test.com", role);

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
                """, id, customerId, restaurantId);

        orderIds.add(id);
        return id;
    }

    @AfterEach
    void cleanup() {

        TransactionTemplate transactionTemplate =
                new TransactionTemplate(transactionManager);

        transactionTemplate.executeWithoutResult(transactionStatus -> {

            // Lock every test order before cleanup.
            for (UUID orderId : orderIds) {

                jdbc.queryForList(
                        "SELECT id FROM orders WHERE id = ? FOR UPDATE",
                        UUID.class,
                        orderId
                );

                // Prevent retry scheduler from treating test orders as READY.
                jdbc.update("""
                        UPDATE orders
                        SET status = 'CANCELLED'
                        WHERE id = ?
                        """, orderId);
            }

            // Delete dependent records before deleting orders.
            for (UUID orderId : orderIds) {

                jdbc.update(
                        "DELETE FROM dispatch_outbox WHERE order_id = ?",
                        orderId
                );

                jdbc.update(
                        "DELETE FROM dispatch_offers WHERE order_id = ?",
                        orderId
                );
            }

            for (UUID orderId : orderIds) {

                jdbc.update(
                        "DELETE FROM orders WHERE id = ?",
                        orderId
                );
            }

            for (UUID riderId : riderIds) {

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

            jdbc.update(
                    "DELETE FROM restaurants WHERE id = ?",
                    restaurantId
            );

            jdbc.update(
                    "DELETE FROM users WHERE id = ?",
                    customerId
            );

            for (UUID riderId : riderIds) {

                jdbc.update(
                        "DELETE FROM users WHERE id = ?",
                        riderId
                );
            }
        });
    }

    @Test
    void threeHundredConcurrentOrdersMustNeverExceedRiderCapacity()
            throws Exception {

        for (int i = 0; i < ORDER_COUNT; i++) {
            createReadyOrder();
        }

        ExecutorService executor =
                Executors.newFixedThreadPool(WORKER_COUNT);

        CountDownLatch ready =
                new CountDownLatch(WORKER_COUNT);

        CountDownLatch start =
                new CountDownLatch(1);

        long startedAt = System.currentTimeMillis();

        try {

            List<Future<UUID>> futures = new ArrayList<>();

            for (UUID orderId : orderIds) {

                futures.add(executor.submit(() -> {

                    ready.countDown();
                    start.await();

                    return dispatchService.dispatchOrder(orderId);
                }));
            }

            assertTrue(
                    ready.await(30, TimeUnit.SECONDS),
                    "Workers did not become ready in time"
            );

            start.countDown();

            int successfulOffers = 0;

            for (Future<UUID> future : futures) {

                UUID offerId = future.get(120, TimeUnit.SECONDS);

                if (offerId != null) {
                    successfulOffers++;
                }
            }

            long elapsedMs =
                    System.currentTimeMillis() - startedAt;

            String orderPlaceholders = String.join(
                    ",",
                    Collections.nCopies(orderIds.size(), "?")
            );

            String riderPlaceholders = String.join(
                    ",",
                    Collections.nCopies(riderIds.size(), "?")
            );

            Object[] orderParams = orderIds.toArray();
            Object[] riderParams = riderIds.toArray();

            // Count live offers belonging to this test's orders.
            Integer totalOffers = jdbc.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM dispatch_offers
                    WHERE status IN ('PENDING', 'ACCEPTED')
                      AND order_id IN (%s)
                    """.formatted(orderPlaceholders),
                    Integer.class,
                    orderParams
            );

            // Check duplicate live offers for test orders.
            Integer duplicateOrderAssignments = jdbc.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM (
                        SELECT order_id
                        FROM dispatch_offers
                        WHERE status IN ('PENDING', 'ACCEPTED')
                          AND order_id IN (%s)
                        GROUP BY order_id
                        HAVING COUNT(*) > 1
                    ) duplicates
                    """.formatted(orderPlaceholders),
                    Integer.class,
                    orderParams
            );

            // Check capacity only for the 100 test riders.
            Integer overCapacityRiders = jdbc.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM riders
                    WHERE active_orders + reserved_orders > capacity
                      AND id IN (%s)
                    """.formatted(riderPlaceholders),
                    Integer.class,
                    riderParams
            );

            Integer totalReserved = jdbc.queryForObject(
                    """
                    SELECT COALESCE(SUM(reserved_orders), 0)
                    FROM riders
                    WHERE id IN (%s)
                    """.formatted(riderPlaceholders),
                    Integer.class,
                    riderParams
            );

            Integer totalActive = jdbc.queryForObject(
                    """
                    SELECT COALESCE(SUM(active_orders), 0)
                    FROM riders
                    WHERE id IN (%s)
                    """.formatted(riderPlaceholders),
                    Integer.class,
                    riderParams
            );

            // Count ALL pending offers for the test riders,
            // including offers for orders outside this test.
            Integer allPendingOffers = jdbc.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM dispatch_offers
                    WHERE rider_id IN (%s)
                      AND status = 'PENDING'
                    """.formatted(riderPlaceholders),
                    Integer.class,
                    riderParams
            );

            // Find live offers for orders outside this load test.
            Integer outsideTestOffers = jdbc.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM dispatch_offers
                    WHERE rider_id IN (%s)
                      AND order_id NOT IN (%s)
                      AND status IN ('PENDING', 'ACCEPTED')
                    """.formatted(riderPlaceholders, orderPlaceholders),
                    Integer.class,
                    Stream.concat(
                            Arrays.stream(riderParams),
                            Arrays.stream(orderParams)
                    ).toArray()
            );

            // Print rider-level reservation mismatches.
            jdbc.query(
                    """
                    SELECT r.id,
                           r.reserved_orders,
                           COUNT(o.id) FILTER (
                               WHERE o.status = 'PENDING'
                           ) AS pending_offers,
                           COUNT(o.id) FILTER (
                               WHERE o.status = 'ACCEPTED'
                           ) AS accepted_offers
                    FROM riders r
                    LEFT JOIN dispatch_offers o
                        ON o.rider_id = r.id
                    WHERE r.id IN (%s)
                    GROUP BY r.id, r.reserved_orders
                    HAVING r.reserved_orders <> COUNT(o.id) FILTER (
                        WHERE o.status = 'PENDING'
                    )
                    """.formatted(riderPlaceholders),
                    (rs, rowNum) -> {
                        System.out.println(
                                "RESERVATION MISMATCH: rider="
                                        + rs.getObject("id")
                                        + ", reserved="
                                        + rs.getInt("reserved_orders")
                                        + ", pending="
                                        + rs.getLong("pending_offers")
                                        + ", accepted="
                                        + rs.getLong("accepted_offers")
                        );
                        return null;
                    },
                    riderParams
            );

            int maximumPossibleAssignments =
                    RIDER_COUNT * RIDER_CAPACITY;

            // Print diagnostics before assertions.
            System.out.println("========== DISPATCH LOAD TEST ==========");
            System.out.println("Riders: " + RIDER_COUNT);
            System.out.println("Orders submitted: " + ORDER_COUNT);
            System.out.println("Concurrent workers: " + WORKER_COUNT);
            System.out.println("Successful offers returned: "
                    + successfulOffers);
            System.out.println("Live offers for test orders: "
                    + totalOffers);
            System.out.println("All pending offers for test riders: "
                    + allPendingOffers);
            System.out.println("Offers outside test orders: "
                    + outsideTestOffers);
            System.out.println("Total reserved: " + totalReserved);
            System.out.println("Total active: " + totalActive);
            System.out.println("Duplicate live assignments: "
                    + duplicateOrderAssignments);
            System.out.println("Over-capacity riders: "
                    + overCapacityRiders);
            System.out.println("Elapsed milliseconds: " + elapsedMs);
            System.out.println("========================================");

            // Returned offer count must match persisted live offers
            // for this test's orders.
            assertEquals(
                    successfulOffers,
                    totalOffers,
                    "Returned offers and database offers must match"
            );

            assertTrue(
                    successfulOffers <= maximumPossibleAssignments,
                    "System exceeded total rider capacity"
            );

            assertTrue(
                    successfulOffers > 0,
                    "No rider offers were created"
            );

            assertEquals(
                    0,
                    duplicateOrderAssignments,
                    "An order received multiple live offers"
            );

            assertEquals(
                    0,
                    overCapacityRiders,
                    "At least one rider exceeded capacity"
            );

            assertTrue(
                    totalReserved + totalActive <= maximumPossibleAssignments,
                    "Total rider occupancy exceeded system capacity"
            );

            // In this test, no offer is accepted or expired.
            // Every reservation must therefore have one pending offer.
            assertEquals(
                    totalReserved,
                    allPendingOffers,
                    "Rider reservations do not match pending offers"
            );

            assertEquals(
                    0,
                    outsideTestOffers,
                    "Background dispatch created offers outside this load test"
            );

            assertTrue(
                    elapsedMs < 120_000,
                    "300 dispatch requests exceeded the 2-minute limit"
            );

        } finally {
            executor.shutdownNow();
        }
    }
}
