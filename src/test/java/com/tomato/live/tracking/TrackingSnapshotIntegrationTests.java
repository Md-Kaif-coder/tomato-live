
package com.tomato.live.tracking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.tomato.live.order.entity.Order;
import com.tomato.live.order.repository.OrderRepository;
import com.tomato.live.restaurant.entity.Restaurant;
import com.tomato.live.restaurant.repository.RestaurantRepository;
import com.tomato.live.rider.entity.Rider;
import com.tomato.live.rider.repository.RiderRepository;
import com.tomato.live.rider.service.RiderLocationService;
import com.tomato.live.tracking.dto.TrackingSnapshotResponse;
import com.tomato.live.tracking.service.TrackingSnapshotService;
import com.tomato.live.user.entity.User;
import com.tomato.live.user.entity.UserRole;
import com.tomato.live.user.repository.UserRepository;

@SpringBootTest
@Transactional
class TrackingSnapshotIntegrationTests {

    @Autowired
    private TrackingSnapshotService trackingSnapshotService;

    @Autowired
    private RiderLocationService riderLocationService;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RestaurantRepository restaurantRepository;

    @Autowired
    private RiderRepository riderRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ApplicationContext applicationContext;

    @PersistenceContext
    private EntityManager entityManager;

    private record TestData(
            UUID customerId,
            UUID otherCustomerId,
            UUID riderId,
            UUID orderId) {
    }

    private TestData createTestData(boolean assignRider) {

        UUID customerId = UUID.randomUUID();
        UUID otherCustomerId = UUID.randomUUID();
        UUID restaurantId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();

        User customer = createUser(
                customerId,
                UserRole.CUSTOMER
        );

        User otherCustomer = createUser(
                otherCustomerId,
                UserRole.CUSTOMER
        );

        User restaurantUser = createUser(
                restaurantId,
                UserRole.RESTAURANT
        );

        User riderUser = createUser(
                riderId,
                UserRole.RIDER
        );

        userRepository.saveAndFlush(customer);
        userRepository.saveAndFlush(otherCustomer);
        userRepository.saveAndFlush(restaurantUser);
        userRepository.saveAndFlush(riderUser);

        Restaurant restaurant = new Restaurant(
                restaurantId,
                "Tracking Test Restaurant",
                28.60,
                77.20
        );

        restaurantRepository.saveAndFlush(restaurant);

        Rider rider = new Rider(
                riderId,
                2,
                28.60,
                77.20
        );

        riderRepository.saveAndFlush(rider);

        UUID orderId = UUID.randomUUID();

        Order order = new Order(
                orderId,
                customerId,
                restaurantId,
                new BigDecimal("498.00"),
                28.60,
                77.20
        );

        orderRepository.saveAndFlush(order);

        if (assignRider) {

            // Flush pending JPA changes before direct JDBC update.
            entityManager.flush();

            JdbcTemplate jdbcTemplate =
                    applicationContext.getBean(JdbcTemplate.class);

            jdbcTemplate.update(
                    """
                    UPDATE orders
                    SET rider_id = ?
                    WHERE id = ?
                    """,
                    riderId,
                    orderId
            );

            // Clear stale JPA entities after direct JDBC update.
            entityManager.clear();

            // Update rider location in PostgreSQL and Redis.
            riderLocationService.updateLocation(
                    riderId,
                    28.60,
                    77.20
            );
        }

        return new TestData(
                customerId,
                otherCustomerId,
                riderId,
                orderId
        );
    }

    private User createUser(UUID id, UserRole role) {

        return new User(
                id,
                role.name().toLowerCase()
                        + "." + id + "@tracking.test",
                passwordEncoder.encode("TestPass@123"),
                "Tracking Test " + role.name(),
                role
        );
    }

    @Test
    void orderWithoutAssignedRiderShouldReturnEmptyRiderDetails() {

        TestData data = createTestData(false);

        TrackingSnapshotResponse snapshot =
                trackingSnapshotService.getSnapshot(
                        data.orderId(),
                        data.customerId(),
                        UserRole.CUSTOMER
                );

        assertEquals(data.orderId(), snapshot.orderId());
        assertEquals("PLACED", snapshot.status());

        assertNull(snapshot.riderId());
        assertNull(snapshot.riderLat());
        assertNull(snapshot.riderLng());
        assertNull(snapshot.etaMinutes());

        assertFalse(snapshot.riderOnline());
        assertNotNull(snapshot.updatedAt());
    }

    @Test
    void onlineAssignedRiderShouldReturnLocationAndEta() {

        TestData data = createTestData(true);

        TrackingSnapshotResponse snapshot =
                trackingSnapshotService.getSnapshot(
                        data.orderId(),
                        data.customerId(),
                        UserRole.CUSTOMER
                );

        assertEquals(data.orderId(), snapshot.orderId());
        assertEquals(data.riderId(), snapshot.riderId());

        assertTrue(snapshot.riderOnline());

        assertEquals(28.60, snapshot.riderLat());
        assertEquals(77.20, snapshot.riderLng());

        // Rider and delivery coordinates are identical.
        assertEquals(0, snapshot.etaMinutes());

        assertNotNull(snapshot.updatedAt());
    }

    @Test
    void anotherCustomerShouldNotAccessOrderTrackingSnapshot() {

        TestData data = createTestData(false);

        assertThrows(
                AccessDeniedException.class,
                () -> trackingSnapshotService.getSnapshot(
                        data.orderId(),
                        data.otherCustomerId(),
                        UserRole.CUSTOMER
                )
        );
    }

    @Test
    void unknownOrderShouldReturnNotFound() {

        UUID unknownOrderId = UUID.randomUUID();

        ResponseStatusException exception = assertThrows(
                ResponseStatusException.class,
                () -> trackingSnapshotService.getSnapshotForOrder(
                        unknownOrderId
                )
        );

        assertEquals(
                404,
                exception.getStatusCode().value()
        );
    }
}
