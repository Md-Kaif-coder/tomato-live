
package com.tomato.live.tracking;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import com.tomato.live.auth.service.AuthService;
import com.tomato.live.restaurant.entity.Restaurant;
import com.tomato.live.restaurant.repository.RestaurantRepository;
import com.tomato.live.rider.entity.Rider;
import com.tomato.live.rider.repository.RiderRepository;
import com.tomato.live.user.entity.User;
import com.tomato.live.user.entity.UserRole;
import com.tomato.live.user.repository.UserRepository;

import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class TrackingEndpointIntegrationTests {

    @Autowired
    private MockMvc mockMvc;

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

    private record Actors(
            String customerToken,
            String otherCustomerToken,
            UUID restaurantId) {
    }

    private Actors createActors() {

        User customer = createUser(UserRole.CUSTOMER);
        User otherCustomer = createUser(UserRole.CUSTOMER);
        User restaurantUser = createUser(UserRole.RESTAURANT);
        User riderUser = createUser(UserRole.RIDER);

        userRepository.saveAndFlush(customer);
        userRepository.saveAndFlush(otherCustomer);
        userRepository.saveAndFlush(restaurantUser);
        userRepository.saveAndFlush(riderUser);

        Restaurant restaurant = new Restaurant(
                restaurantUser.getId(),
                "Tracking Endpoint Restaurant",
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

        return new Actors(
                authService.generateAuthResponse(customer).token(),
                authService.generateAuthResponse(otherCustomer).token(),
                restaurant.getId()
        );
    }

    private User createUser(UserRole role) {

        UUID id = UUID.randomUUID();

        return new User(
                id,
                role.name().toLowerCase() + "." + id + "@tracking.test",
                passwordEncoder.encode("TestPass@123"),
                "Tracking " + role.name(),
                role
        );
    }

    private UUID createOrder(Actors actors) throws Exception {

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

        String response = mockMvc.perform(
                        post("/api/orders")
                                .header(
                                        "Authorization",
                                        "Bearer " + actors.customerToken()
                                )
                                .header(
                                        "Idempotency-Key",
                                        UUID.randomUUID().toString()
                                )
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body)
                )
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        return UUID.fromString(
                objectMapper.readTree(response).get("id").asString()
        );
    }

   
@Test
void customerShouldStartTrackingConnection() throws Exception {

    Actors actors = createActors();
    UUID orderId = createOrder(actors);

    mockMvc.perform(
            get("/api/orders/{id}/track", orderId)
                    .header(
                            "Authorization",
                            "Bearer " + actors.customerToken()
                    )
                    .accept(MediaType.TEXT_EVENT_STREAM)
    )
    .andExpect(status().isOk())
    .andExpect(request().asyncStarted());
}

    @Test
    void anotherCustomerShouldNotAccessTrackingEndpoint()
            throws Exception {

        Actors actors = createActors();
        UUID orderId = createOrder(actors);

        mockMvc.perform(
                        get("/api/orders/{id}/track", orderId)
                                .header(
                                        "Authorization",
                                        "Bearer " + actors.otherCustomerToken()
                                )
                                .accept(MediaType.TEXT_EVENT_STREAM)
                )
                .andExpect(status().isForbidden());
    }

    @Test
    void unauthenticatedUserShouldNotAccessTrackingEndpoint()
            throws Exception {

        UUID orderId = UUID.randomUUID();

        mockMvc.perform(
                        get("/api/orders/{id}/track", orderId)
                                .accept(MediaType.TEXT_EVENT_STREAM)
                )
                .andExpect(status().isUnauthorized());
    }
}
