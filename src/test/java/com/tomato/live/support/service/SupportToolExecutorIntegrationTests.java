
package com.tomato.live.support.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import tools.jackson.databind.ObjectMapper;

import com.tomato.live.auth.service.AuthService;
import com.tomato.live.rider.entity.Rider;
import com.tomato.live.rider.repository.RiderRepository;
import com.tomato.live.restaurant.entity.Restaurant;
import com.tomato.live.restaurant.repository.RestaurantRepository;
import com.tomato.live.user.entity.User;
import com.tomato.live.user.entity.UserRole;
import com.tomato.live.user.repository.UserRepository;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class SupportToolExecutorIntegrationTests {

    @Autowired
    private SupportToolExecutor supportToolExecutor;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RestaurantRepository restaurantRepository;

    @Autowired
    private RiderRepository riderRepository;

    @Autowired
    private AuthService authService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ObjectMapper objectMapper;

    @PersistenceContext
    private EntityManager entityManager;

    private record TestActors(
            UUID customerId,
            String customerToken,
            UUID restaurantId,
            UUID riderId) {
    }

    private TestActors createActors() {

        User customer = new User(
                UUID.randomUUID(),
                "customer." + UUID.randomUUID() + "@test.com",
                passwordEncoder.encode("TestPass@123"),
                "Test Customer",
                UserRole.CUSTOMER
        );

        User restaurantUser = new User(
                UUID.randomUUID(),
                "restaurant." + UUID.randomUUID() + "@test.com",
                passwordEncoder.encode("TestPass@123"),
                "Test Restaurant",
                UserRole.RESTAURANT
        );

        User riderUser = new User(
                UUID.randomUUID(),
                "rider." + UUID.randomUUID() + "@test.com",
                passwordEncoder.encode("TestPass@123"),
                "Test Rider",
                UserRole.RIDER
        );

        userRepository.saveAndFlush(customer);
        userRepository.saveAndFlush(restaurantUser);
        userRepository.saveAndFlush(riderUser);

        Restaurant restaurant = new Restaurant(
                restaurantUser.getId(),
                "Test Restaurant",
                28.61,
                77.21
        );

        restaurantRepository.saveAndFlush(restaurant);

        Rider rider = new Rider(
                riderUser.getId(),
                2,
                28.60,
                77.20
        );

        riderRepository.saveAndFlush(rider);

        return new TestActors(
                customer.getId(),
                authService.generateAuthResponse(customer).token(),
                restaurant.getId(),
                rider.getId()
        );
    }

    private UUID createTestOrder(TestActors actors) throws Exception {

        String body = """
                {
                    "restaurant_id": "%s",
                    "items": [
                        {
                            "name": "Paneer Pizza",
                            "quantity": 2,
                            "unit_price": 249.00
                        }
                    ],
                    "delivery_lat": 28.60,
                    "delivery_lng": 77.20
                }
                """.formatted(actors.restaurantId());

        String response = mockMvc.perform(post("/api/orders")
                        .header("Authorization",
                                "Bearer " + actors.customerToken())
                        .header("Idempotency-Key",
                                UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        return UUID.fromString(
                objectMapper.readTree(response).get("id").asString()
        );
    }

    private void assignRiderToOrder(UUID orderId, UUID riderId) {

        entityManager.flush();

        int riderUpdated = jdbcTemplate.update(
                """
                UPDATE riders
                SET active_orders = active_orders + 1
                WHERE id = ?
                  AND active_orders + reserved_orders < capacity
                """,
                riderId
        );

        if (riderUpdated != 1) {
            throw new IllegalStateException(
                    "Test fixture could not allocate rider capacity"
            );
        }

        int orderUpdated = jdbcTemplate.update(
                """
                UPDATE orders
                SET rider_id = ?
                WHERE id = ?
                  AND rider_id IS NULL
                """,
                riderId,
                orderId
        );

        if (orderUpdated != 1) {
            throw new IllegalStateException(
                    "Test fixture could not assign rider to order"
            );
        }

        entityManager.clear();
    }

    @Test
    void shouldExecuteGetOrderTool() throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        Object result = supportToolExecutor.execute(
                "get_order",
                orderId,
                actors.customerId(),
                UserRole.CUSTOMER
        );

        assertNotNull(result);
        assertTrue(result instanceof Map<?, ?>);
        assertFalse(((Map<?, ?>) result).isEmpty());
    }

    @Test
    void shouldExecuteGetRiderLocationTool() throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        assignRiderToOrder(orderId, actors.riderId());

        Object result = supportToolExecutor.execute(
                "get_rider_location",
                orderId,
                actors.customerId(),
                UserRole.CUSTOMER
        );

        assertNotNull(result);
        assertTrue(result instanceof Map<?, ?>);
        assertFalse(((Map<?, ?>) result).isEmpty());
    }

    @Test
    void shouldExecuteGetStatusHistoryTool() throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        Object result = supportToolExecutor.execute(
                "get_status_history",
                orderId,
                actors.customerId(),
                UserRole.CUSTOMER
        );

        assertNotNull(result);
        assertTrue(result instanceof Map<?, ?>);
        assertFalse(((Map<?, ?>) result).isEmpty());
    }

    @Test
    void shouldExecuteClassifyDelayTool() throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        Object result = supportToolExecutor.execute(
                "classify_delay",
                orderId,
                actors.customerId(),
                UserRole.CUSTOMER
        );

        assertNotNull(result);
        assertTrue(result instanceof Map<?, ?>);
        assertFalse(((Map<?, ?>) result).isEmpty());
    }

    @Test
    void shouldRejectUnknownTool() throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        assertThrows(
                IllegalArgumentException.class,
                () -> supportToolExecutor.execute(
                        "unknown_tool",
                        orderId,
                        actors.customerId(),
                        UserRole.CUSTOMER
                )
        );
    }

    @Test
    void shouldRejectMissingOrder() {

        TestActors actors = createActors();

        assertThrows(
                ResponseStatusException.class,
                () -> supportToolExecutor.execute(
                        "get_order",
                        UUID.randomUUID(),
                        actors.customerId(),
                        UserRole.CUSTOMER
                )
        );
    }

    @Test
    void shouldRejectUnauthorizedRiderAccess() throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        // This rider is not assigned to this order.
        assertThrows(
                AccessDeniedException.class,
                () -> supportToolExecutor.execute(
                        "get_order",
                        orderId,
                        actors.riderId(),
                        UserRole.RIDER
                )
        );
    }
}
