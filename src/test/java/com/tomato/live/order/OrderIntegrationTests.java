
package com.tomato.live.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import com.tomato.live.auth.service.AuthService;
import com.tomato.live.order.repository.OrderItemRepository;
import com.tomato.live.order.repository.OrderRepository;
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
class OrderIntegrationTests {

    @Autowired
    private MockMvc mockMvc;

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RiderRepository riderRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RestaurantRepository restaurantRepository;

    @Autowired
    private AuthService authService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private OrderItemRepository orderItemRepository;

    @Autowired
    private ObjectMapper objectMapper;

    private record TestActors(
            String customerToken,
            String restaurantToken,
            String riderToken,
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
                authService.generateAuthResponse(customer).token(),
                authService.generateAuthResponse(restaurantUser).token(),
                authService.generateAuthResponse(riderUser).token(),
                restaurant.getId(),
                rider.getId()
        );
    }

    private String orderBody(UUID restaurantId) {

        return """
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
                """.formatted(restaurantId);
    }

    private UUID createTestOrder(TestActors actors) throws Exception {

        String response = mockMvc.perform(post("/api/orders")
                        .header("Authorization",
                                "Bearer " + actors.customerToken())
                        .header("Idempotency-Key",
                                UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody(actors.restaurantId())))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        return UUID.fromString(
                objectMapper.readTree(response).get("id").asString()
        );
    }

    private void updateOrderStatus(
            UUID orderId,
            String token,
            String targetStatus,
            int expectedHttpStatus) throws Exception {

        mockMvc.perform(post("/api/orders/{id}/status", orderId)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"status":"%s"}
                                """.formatted(targetStatus)))
                .andExpect(status().is(expectedHttpStatus));
    }

    private void markOrderPaid(UUID orderId) {

        jdbcTemplate.update(
                """
                UPDATE orders
                SET payment_status = 'PAID'
                WHERE id = ?
                """,
                orderId
        );
    }

    /**
     * Test fixture for an already accepted dispatch assignment.
     *
     * Mirrors the capacity accounting performed by the real
     * dispatch acceptance flow:
     * - one active slot is allocated to the rider;
     * - the order is assigned to that rider.
     *
     * Both changes participate in the test transaction.
     */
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
    void shouldCreateOrderAndPersistItems() throws Exception {

        TestActors actors = createActors();
        String key = UUID.randomUUID().toString();

        String response = mockMvc.perform(post("/api/orders")
                        .header("Authorization",
                                "Bearer " + actors.customerToken())
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody(actors.restaurantId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.total").value(498.00))
                .andReturn()
                .getResponse()
                .getContentAsString();

        UUID orderId = UUID.fromString(
                objectMapper.readTree(response).get("id").asString()
        );

        assertTrue(orderRepository.existsById(orderId));

        assertEquals(
                1,
                orderItemRepository.findByOrderId(orderId).size()
        );

        Integer historyCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM order_status_history
                WHERE order_id = ?
                  AND from_status IS NULL
                  AND to_status = 'PLACED'
                """,
                Integer.class,
                orderId
        );

        assertEquals(1, historyCount);
    }

    @Test
    void sameIdempotencyKeyAndBodyShouldReturnSameOrder()
            throws Exception {

        TestActors actors = createActors();
        String key = UUID.randomUUID().toString();
        String body = orderBody(actors.restaurantId());

        String firstResponse = mockMvc.perform(post("/api/orders")
                        .header("Authorization",
                                "Bearer " + actors.customerToken())
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String secondResponse = mockMvc.perform(post("/api/orders")
                        .header("Authorization",
                                "Bearer " + actors.customerToken())
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        String firstId = objectMapper.readTree(firstResponse)
                .get("id").asString();

        String secondId = objectMapper.readTree(secondResponse)
                .get("id").asString();

        assertEquals(firstId, secondId);
    }

    @Test
    void sameKeyWithDifferentBodyShouldReturn422() throws Exception {

        TestActors actors = createActors();
        String key = UUID.randomUUID().toString();

        mockMvc.perform(post("/api/orders")
                        .header("Authorization",
                                "Bearer " + actors.customerToken())
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody(actors.restaurantId())))
                .andExpect(status().isCreated());

        String changedBody = """
                {
                    "restaurant_id": "%s",
                    "items": [
                        {
                            "name": "Burger",
                            "quantity": 1,
                            "unit_price": 150.00
                        }
                    ],
                    "delivery_lat": 28.60,
                    "delivery_lng": 77.20
                }
                """.formatted(actors.restaurantId());

        mockMvc.perform(post("/api/orders")
                        .header("Authorization",
                                "Bearer " + actors.customerToken())
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(changedBody))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code")
                        .value("IDEMPOTENCY_CONFLICT"));
    }

    @Test
    void restaurantRoleShouldNotCreateOrder() throws Exception {

        TestActors actors = createActors();

        mockMvc.perform(post("/api/orders")
                        .header("Authorization",
                                "Bearer " + actors.restaurantToken())
                        .header("Idempotency-Key",
                                UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(orderBody(actors.restaurantId())))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    void invalidOrderRequestShouldReturn400() throws Exception {

        TestActors actors = createActors();

        String invalidBody = """
                {
                    "restaurant_id": "%s",
                    "items": [],
                    "delivery_lat": 28.60,
                    "delivery_lng": 77.20
                }
                """.formatted(actors.restaurantId());

        mockMvc.perform(post("/api/orders")
                        .header("Authorization",
                                "Bearer " + actors.customerToken())
                        .header("Idempotency-Key",
                                UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code")
                        .value("VALIDATION_ERROR"));
    }

    @Test
    void customerShouldGetOwnOrder() throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        mockMvc.perform(get("/api/orders/{id}", orderId)
                        .header("Authorization",
                                "Bearer " + actors.customerToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(orderId.toString()))
                .andExpect(jsonPath("$.status").value("PLACED"))
                .andExpect(jsonPath("$.total").value(498.00));
    }

    @Test
    void customerShouldNotGetAnotherCustomersOrder() throws Exception {

        TestActors owner = createActors();
        TestActors other = createActors();

        UUID orderId = createTestOrder(owner);

        mockMvc.perform(get("/api/orders/{id}", orderId)
                        .header("Authorization",
                                "Bearer " + other.customerToken()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    void restaurantShouldNotAcceptUnpaidOrder() throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        updateOrderStatus(
                orderId,
                actors.restaurantToken(),
                "ACCEPTED",
                409
        );
    }

    @Test
    void customerShouldCancelOwnPendingOrder() throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        updateOrderStatus(
                orderId,
                actors.customerToken(),
                "CANCELLED",
                200
        );

        mockMvc.perform(get("/api/orders/{id}", orderId)
                        .header("Authorization",
                                "Bearer " + actors.customerToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    @Test
    void completeOrderLifecycleShouldWorkAndPersistHistory()
            throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        // Payment is marked PAID directly in test DB.
        // Actual payment webhook is tested in M6.
        markOrderPaid(orderId);

        // PLACED -> ACCEPTED
        updateOrderStatus(
                orderId,
                actors.restaurantToken(),
                "ACCEPTED",
                200
        );

        // ACCEPTED -> READY
        updateOrderStatus(
                orderId,
                actors.restaurantToken(),
                "READY",
                200
        );

        // Test fixture simulates a successful dispatch assignment.
        assignRiderToOrder(orderId, actors.riderId());

        // READY -> PICKED_UP
        updateOrderStatus(
                orderId,
                actors.riderToken(),
                "PICKED_UP",
                200
        );

        // PICKED_UP -> DELIVERED
        updateOrderStatus(
                orderId,
                actors.riderToken(),
                "DELIVERED",
                200
        );

        mockMvc.perform(get("/api/orders/{id}", orderId)
                        .header("Authorization",
                                "Bearer " + actors.customerToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DELIVERED"));

        // Verify rider capacity was released after delivery.
        Integer activeOrders = jdbcTemplate.queryForObject(
                """
                SELECT active_orders
                FROM riders
                WHERE id = ?
                """,
                Integer.class,
                actors.riderId()
        );

        assertEquals(0, activeOrders);

        List<String> history = jdbcTemplate.queryForList(
                """
                SELECT to_status
                FROM order_status_history
                WHERE order_id = ?
                ORDER BY id
                """,
                String.class,
                orderId
        );

        assertEquals(
                List.of(
                        "PLACED",
                        "ACCEPTED",
                        "READY",
                        "PICKED_UP",
                        "DELIVERED"
                ),
                history
        );
    }

    @Test
    void differentRestaurantShouldNotAcceptOrder() throws Exception {

        TestActors owner = createActors();
        TestActors other = createActors();

        UUID orderId = createTestOrder(owner);
        markOrderPaid(orderId);

        updateOrderStatus(
                orderId,
                other.restaurantToken(),
                "ACCEPTED",
                403
        );
    }

   @Test
void illegalTransitionShouldReturn409() throws Exception {

    TestActors actors = createActors();
    UUID orderId = createTestOrder(actors);

    // Flush pending JPA changes before direct JDBC update.
    entityManager.flush();

    // Set rider ownership only.
    // Capacity allocation is not required for this illegal transition test.
    jdbcTemplate.update(
            """
            UPDATE orders
            SET rider_id = ?
            WHERE id = ?
            """,
            actors.riderId(),
            orderId
    );

    // Clear stale JPA entities so the service reads updated rider_id.
    entityManager.clear();

    // Ownership passes, but PLACED -> DELIVERED is an illegal transition.
    updateOrderStatus(
            orderId,
            actors.riderToken(),
            "DELIVERED",
            409
    );
}

    @Test
    void paidOrderShouldNotBeCancelled() throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        markOrderPaid(orderId);

        updateOrderStatus(
                orderId,
                actors.customerToken(),
                "CANCELLED",
                409
        );

        mockMvc.perform(get("/api/orders/{id}", orderId)
                        .header("Authorization",
                                "Bearer " + actors.customerToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PLACED"));
    }

    @Test
    void riderShouldNotPickUpOrderAssignedToAnotherRider()
            throws Exception {

        TestActors owner = createActors();
        TestActors other = createActors();

        UUID orderId = createTestOrder(owner);

        markOrderPaid(orderId);

        updateOrderStatus(
                orderId,
                owner.restaurantToken(),
                "ACCEPTED",
                200
        );

        updateOrderStatus(
                orderId,
                owner.restaurantToken(),
                "READY",
                200
        );

        assignRiderToOrder(orderId, owner.riderId());

        updateOrderStatus(
                orderId,
                other.riderToken(),
                "PICKED_UP",
                403
        );
    }
}
