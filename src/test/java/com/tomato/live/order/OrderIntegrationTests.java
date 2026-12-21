
package com.tomato.live.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import com.tomato.live.auth.service.AuthService;
import com.tomato.live.order.repository.OrderItemRepository;
import com.tomato.live.order.repository.OrderRepository;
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
            UUID restaurantId) {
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

        userRepository.saveAndFlush(customer);
        userRepository.saveAndFlush(restaurantUser);

        Restaurant restaurant = new Restaurant(
                restaurantUser.getId(),
                "Test Restaurant",
                28.61,
                77.21
        );

        restaurantRepository.saveAndFlush(restaurant);

        return new TestActors(
                authService.generateAuthResponse(customer).token(),
                authService.generateAuthResponse(restaurantUser).token(),
                restaurant.getId()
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
}
