
package com.tomato.live.dispatch;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import com.tomato.live.dispatch.service.OfferService;
import com.tomato.live.dispatch.service.DispatchRetryScheduler;

import com.tomato.live.dispatch.service.DispatchService;
import com.tomato.live.rider.service.RiderLocationService;

@SpringBootTest
@Transactional
class DispatchIntegrationTests {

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
    private UUID orderId;

    private final java.util.List<UUID> riderIds =
            new java.util.ArrayList<>();

    @BeforeEach
    void setUp() {

        customerId = createUser("CUSTOMER");
        restaurantId = createUser("RESTAURANT");

        jdbc.update("""
                INSERT INTO restaurants(id, name, lat, lng)
                VALUES (?, 'Test Restaurant', 28.6100, 77.2100)
                """, restaurantId);

        orderId = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO orders(
                    id, customer_id, restaurant_id, status,
                    payment_status, total, delivery_lat, delivery_lng
                )
                VALUES (?, ?, ?, 'READY', 'PAID', 498.00, 28.60, 77.20)
                """, orderId, customerId, restaurantId);
    }

    @AfterEach
    void cleanRedis() {

        for (UUID riderId : riderIds) {
            redis.opsForGeo().remove(
                    RiderLocationService.RIDER_GEO_KEY,
                    riderId.toString()
            );

            redis.opsForZSet().remove(
                    RiderLocationService.RIDER_LAST_SEEN_KEY,
                    riderId.toString()
            );
        }
    }

    private UUID createUser(String role) {

        UUID id = UUID.randomUUID();

        jdbc.update("""
                INSERT INTO users(id, email, password_hash, name, role)
                VALUES (?, ?, 'test-hash', 'Test User', ?)
                """, id, id + "@dispatch-test.com", role);

        return id;
    }

    private UUID createRider(
            double lat,
            double lng,
            int capacity,
            int activeOrders,
            boolean available) {

        UUID riderId = createUser("RIDER");

        jdbc.update("""
                INSERT INTO riders(
                    id, capacity, active_orders, reserved_orders,
                    is_available, lat, lng
                )
                VALUES (?, ?, ?, 0, ?, ?, ?)
                """,
                riderId, capacity, activeOrders, available, lat, lng);

        riderIds.add(riderId);

        redis.opsForGeo().add(
                RiderLocationService.RIDER_GEO_KEY,
                new Point(lng, lat),
                riderId.toString()
        );

        redis.opsForZSet().add(
                RiderLocationService.RIDER_LAST_SEEN_KEY,
                riderId.toString(),
                System.currentTimeMillis()
        );

        return riderId;
    }

    private UUID offeredRider(UUID offerId) {

        return jdbc.queryForObject("""
                SELECT rider_id
                FROM dispatch_offers
                WHERE id = ?
                """, UUID.class, offerId);
    }

    @Test
    void shouldAssignNearestAvailableRider() {

        createRider(28.6100, 77.2150, 2, 0, true);
        UUID nearest = createRider(28.6100, 77.2110, 2, 0, true);

        UUID offerId = dispatchService.dispatchOrder(orderId);

        assertNotNull(offerId);
        assertEquals(nearest, offeredRider(offerId));

        Integer reserved = jdbc.queryForObject("""
                SELECT reserved_orders FROM riders WHERE id = ?
                """, Integer.class, nearest);

        assertEquals(1, reserved);
    }

    @Test
    void shouldNotAssignRiderOutsideFiveKmRadius() {

        createRider(28.7000, 77.2100, 2, 0, true);

        UUID offerId = dispatchService.dispatchOrder(orderId);

        assertNull(offerId);

        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM dispatch_offers
                WHERE order_id = ?
                """, Integer.class, orderId);

        assertEquals(0, count);
    }

    @Test
    void shouldSkipOfflineRider() {

        UUID riderId = createRider(
                28.6100, 77.2110, 2, 0, true);

        redis.opsForZSet().add(
                RiderLocationService.RIDER_LAST_SEEN_KEY,
                riderId.toString(),
                System.currentTimeMillis() - 61_000
        );

        UUID offerId = dispatchService.dispatchOrder(orderId);

        assertNull(offerId);
    }

    @Test
    void shouldSkipRiderAtFullCapacity() {

        createRider(28.6100, 77.2110, 2, 2, true);

        UUID offerId = dispatchService.dispatchOrder(orderId);

        assertNull(offerId);
    }

    @Test
    void shouldNotCreateDuplicateOfferForSameOrder() {

        UUID riderId = createRider(
                28.6100, 77.2110, 2, 0, true);

        UUID firstOffer = dispatchService.dispatchOrder(orderId);

        UUID secondOffer = dispatchService.dispatchOrder(orderId);

        assertNotNull(firstOffer);
        assertNull(secondOffer);

        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM dispatch_offers
                WHERE order_id = ? AND rider_id = ?
                """, Integer.class, orderId, riderId);

        assertEquals(1, count);
    }

    @Test
    void shouldNotDispatchNonReadyOrder() {

        jdbc.update("""
                UPDATE orders SET status = 'PLACED' WHERE id = ?
                """, orderId);

        createRider(28.6100, 77.2110, 2, 0, true);

        UUID offerId = dispatchService.dispatchOrder(orderId);

        assertNull(offerId);
    }

    @Test
void shouldAcceptOfferAndMoveReservationToActive() {

    UUID riderId = createRider(
            28.6100, 77.2110, 2, 0, true);

    UUID offerId = dispatchService.dispatchOrder(orderId);

    assertNotNull(offerId);

    UUID acceptedOrderId =
            offerService.acceptOffer(riderId, offerId);

    assertEquals(orderId, acceptedOrderId);

    Integer reserved = jdbc.queryForObject(
            "SELECT reserved_orders FROM riders WHERE id = ?",
            Integer.class, riderId);

    Integer active = jdbc.queryForObject(
            "SELECT active_orders FROM riders WHERE id = ?",
            Integer.class, riderId);

    UUID assignedRider = jdbc.queryForObject(
            "SELECT rider_id FROM orders WHERE id = ?",
            UUID.class, orderId);

    String orderStatus = jdbc.queryForObject(
            "SELECT status FROM orders WHERE id = ?",
            String.class, orderId);

    String offerStatus = jdbc.queryForObject(
            "SELECT status FROM dispatch_offers WHERE id = ?",
            String.class, offerId);

    assertEquals(0, reserved);
    assertEquals(1, active);
    assertEquals(riderId, assignedRider);
    assertEquals("READY", orderStatus);
    assertEquals("ACCEPTED", offerStatus);
}


@Test
void shouldRejectExpiredOfferAcceptance() {

    UUID riderId = createRider(
            28.6100, 77.2110, 2, 0, true);

    UUID offerId = dispatchService.dispatchOrder(orderId);

    assertNotNull(offerId);

    jdbc.update("""
            UPDATE dispatch_offers
            SET created_at = NOW() - INTERVAL '31 seconds',
                expires_at = NOW() - INTERVAL '1 second'
            WHERE id = ?
            """, offerId);

    assertThrows(RuntimeException.class,
            () -> offerService.acceptOffer(riderId, offerId));

    String status = jdbc.queryForObject("""
            SELECT status FROM dispatch_offers WHERE id = ?
            """, String.class, offerId);

    Integer reserved = jdbc.queryForObject("""
            SELECT reserved_orders FROM riders WHERE id = ?
            """, Integer.class, riderId);

    assertEquals("PENDING", status);
    assertEquals(1, reserved);
}

@Test
void shouldAllowRiderToAcceptTwoOffersWithinCapacity() {

    UUID riderId = createRider(
            28.6100, 77.2110, 2, 0, true);

    UUID secondOrderId = UUID.randomUUID();

    jdbc.update("""
            INSERT INTO orders(
                id, customer_id, restaurant_id, status,
                payment_status, total, delivery_lat, delivery_lng
            )
            VALUES (?, ?, ?, 'READY', 'PAID', 300.00, 28.60, 77.20)
            """, secondOrderId, customerId, restaurantId);

    UUID firstOffer = dispatchService.dispatchOrder(orderId);
    UUID secondOffer = dispatchService.dispatchOrder(secondOrderId);

    assertNotNull(firstOffer);
    assertNotNull(secondOffer);

    offerService.acceptOffer(riderId, firstOffer);
    offerService.acceptOffer(riderId, secondOffer);

    Integer active = jdbc.queryForObject("""
            SELECT active_orders FROM riders WHERE id = ?
            """, Integer.class, riderId);

    Integer reserved = jdbc.queryForObject("""
            SELECT reserved_orders FROM riders WHERE id = ?
            """, Integer.class, riderId);

    assertEquals(2, active);
    assertEquals(0, reserved);
}

@Test
void shouldExpireOfferReleaseCapacityAndReassignNextRider() {

    UUID firstRider = createRider(
            28.6100, 77.2110, 2, 0, true);

    UUID secondRider = createRider(
            28.6100, 77.2120, 2, 0, true);

    UUID firstOffer = dispatchService.dispatchOrder(orderId);

    assertNotNull(firstOffer);
    assertEquals(firstRider, offeredRider(firstOffer));

jdbc.update("""
        UPDATE dispatch_offers
        SET created_at = NOW() - INTERVAL '31 seconds',
            expires_at = NOW() - INTERVAL '1 second'
        WHERE id = ?
        """, firstOffer);

    retryScheduler.expirePendingOffers();

    String expiredStatus = jdbc.queryForObject("""
            SELECT status FROM dispatch_offers WHERE id = ?
            """, String.class, firstOffer);

    Integer releasedReservation = jdbc.queryForObject("""
            SELECT reserved_orders FROM riders WHERE id = ?
            """, Integer.class, firstRider);

    assertEquals("EXPIRED", expiredStatus);
    assertEquals(0, releasedReservation);

    UUID secondOffer = dispatchService.dispatchOrder(orderId);

    assertNotNull(secondOffer);
    assertEquals(secondRider, offeredRider(secondOffer));
}
}
