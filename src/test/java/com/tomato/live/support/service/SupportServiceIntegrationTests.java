
package com.tomato.live.support.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import com.tomato.live.auth.service.AuthService;
import com.tomato.live.order.service.OrderDetailsService;
import com.tomato.live.rider.entity.Rider;
import com.tomato.live.rider.repository.RiderRepository;
import com.tomato.live.restaurant.entity.Restaurant;
import com.tomato.live.restaurant.repository.RestaurantRepository;
import com.tomato.live.support.dto.SupportAskRequest;
import com.tomato.live.support.dto.SupportAskResponse;
import com.tomato.live.user.entity.User;
import com.tomato.live.user.entity.UserRole;
import com.tomato.live.user.repository.UserRepository;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class SupportServiceIntegrationTests {

    @Autowired
    private SupportService supportService;

    @Autowired
    private OrderDetailsService orderDetailsService;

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

    @MockitoBean
    private GeminiSupportClient geminiSupportClient;

    private record TestActors(
            UUID customerId,
            String customerToken,
            UUID restaurantId,
            UUID riderId) {
    }

    @BeforeEach
    void configureGeminiFallback() {
        when(geminiSupportClient.generateAnswer(
                anyString(),
                any(UUID.class),
                any(UUID.class),
                any(UserRole.class)
        )).thenReturn(Optional.empty());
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

        assertEquals(1, riderUpdated);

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

        assertEquals(1, orderUpdated);
        entityManager.clear();
    }

    @Test
    void shouldReturnGroundedFallbackWhenRiderIsNotAssigned()
            throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        SupportAskResponse response = supportService.ask(
                actors.customerId(),
                UserRole.CUSTOMER,
                new SupportAskRequest(orderId, "Where is my order?")
        );

        assertEquals(orderId, response.orderId());
        assertEquals("PLACED", response.orderStatus());
        assertFalse(response.riderAssigned());
        assertFalse(response.riderOnline());
        assertNull(response.riderLat());
        assertNull(response.riderLng());
        assertNull(response.etaMinutes());

        assertTrue(response.answer().contains(
                "A rider has not been assigned yet."
        ));

        assertNotNull(response.statusHistory());
        assertFalse(response.statusHistory().isEmpty());
        assertNotNull(response.generatedAt());
    }

    @Test
    void shouldReturnDeterministicDelayFallback()
            throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        SupportAskResponse response = supportService.ask(
                actors.customerId(),
                UserRole.CUSTOMER,
                new SupportAskRequest(orderId, "Why is my order delayed?")
        );

        assertEquals("PLACED", response.orderStatus());
        assertEquals("NO_CONFIRMED_DELAY", response.delayReason());

        assertEquals(
                "Current order data does not confirm a specific delay reason.",
                response.answer()
        );
    }

    @Test
    void shouldRejectAccessToAnotherCustomersOrder()
            throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        assertThrows(
                AccessDeniedException.class,
                () -> supportService.ask(
                        UUID.randomUUID(),
                        UserRole.CUSTOMER,
                        new SupportAskRequest(orderId, "Where is my order?")
                )
        );
    }

    @Test
    void shouldReportAssignedRiderLocationAsUnavailableWhenNoLocationExists()
            throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        assignRiderToOrder(orderId, actors.riderId());

        SupportAskResponse response = supportService.ask(
                actors.customerId(),
                UserRole.CUSTOMER,
                new SupportAskRequest(orderId, "Where is my rider?")
        );

        assertTrue(response.riderAssigned());
        assertFalse(response.riderOnline());
        assertNull(response.riderLat());
        assertNull(response.riderLng());

        assertTrue(response.answer().contains(
                "latest location is currently unavailable"
        ));
    }

    @Test
    void shouldReturnSupportResponseThroughCustomerEndpoint()
            throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization",
                                "Bearer " + actors.customerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new SupportAskRequest(
                                        orderId,
                                        "Where is my order?"
                                )
                        )))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(orderId.toString()))
                .andExpect(jsonPath("$.orderStatus").value("PLACED"))
                .andExpect(jsonPath("$.riderAssigned").value(false))
                .andExpect(jsonPath("$.riderOnline").value(false))
                .andExpect(jsonPath("$.answer").isNotEmpty());
    }

    @Test
    void shouldRejectBlankQuestion() throws Exception {

        TestActors actors = createActors();
        UUID orderId = createTestOrder(actors);

        mockMvc.perform(post("/api/support/ask")
                        .header("Authorization",
                                "Bearer " + actors.customerToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                    "orderId": "%s",
                                    "question": "   "
                                }
                                """.formatted(orderId)))
                .andExpect(status().isBadRequest());
    }
}
