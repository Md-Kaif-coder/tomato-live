
package com.tomato.live.rider;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import com.tomato.live.auth.service.AuthService;
import com.tomato.live.rider.entity.Rider;
import com.tomato.live.rider.repository.RiderRepository;
import com.tomato.live.rider.service.RiderLocationService;
import com.tomato.live.user.entity.User;
import com.tomato.live.user.entity.UserRole;
import com.tomato.live.user.repository.UserRepository;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class RiderLocationIntegrationTests {

    private static final String GEO_KEY = "riders:locations";
    private static final String LAST_SEEN_KEY = "riders:last-seen";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RiderRepository riderRepository;

    @Autowired
    private AuthService authService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RiderLocationService riderLocationService;

    private UUID riderId;
    private String riderToken;
    private String customerToken;

    @BeforeEach
    void setUp() {

        riderId = UUID.randomUUID();

        User riderUser = new User(
                riderId,
                "rider." + riderId + "@test.com",
                passwordEncoder.encode("TestPass@123"),
                "Test Rider",
                UserRole.RIDER
        );

        userRepository.saveAndFlush(riderUser);

        Rider rider = new Rider(riderId, 2, 28.60, 77.20);
        riderRepository.saveAndFlush(rider);

        riderToken = authService.generateAuthResponse(riderUser).token();

        UUID customerId = UUID.randomUUID();

        User customer = new User(
                customerId,
                "customer." + customerId + "@test.com",
                passwordEncoder.encode("TestPass@123"),
                "Test Customer",
                UserRole.CUSTOMER
        );

        userRepository.saveAndFlush(customer);

        customerToken = authService.generateAuthResponse(customer).token();
    }

    @AfterEach
    void cleanRedis() {
        redisTemplate.opsForGeo().remove(GEO_KEY, riderId.toString());
        redisTemplate.opsForZSet().remove(LAST_SEEN_KEY, riderId.toString());
    }

    @Test
    void riderCanUpdateOwnLocation() throws Exception {

        mockMvc.perform(post("/api/riders/{id}/location", riderId)
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "lat": 28.6139,
                                  "lng": 77.2090
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riderId").value(riderId.toString()))
                .andExpect(jsonPath("$.lat").value(28.6139))
                .andExpect(jsonPath("$.lng").value(77.2090))
                .andExpect(jsonPath("$.online").value(true));

        Double lat = jdbcTemplate.queryForObject(
                "SELECT lat FROM riders WHERE id = ?",
                Double.class,
                riderId
        );

        assertNotNull(lat);
        assertTrue(Math.abs(lat - 28.6139) < 0.000001);

        assertNotNull(redisTemplate.opsForZSet()
                .score(LAST_SEEN_KEY, riderId.toString()));

        assertNotNull(redisTemplate.opsForGeo()
                .position(GEO_KEY, riderId.toString()));
    }

    @Test
    void invalidLatitudeIsRejected() throws Exception {

        mockMvc.perform(post("/api/riders/{id}/location", riderId)
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"lat": 95.0, "lng": 77.2090}
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void invalidLongitudeIsRejected() throws Exception {

        mockMvc.perform(post("/api/riders/{id}/location", riderId)
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"lat": 28.6139, "lng": 190.0}
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void missingCoordinatesAreRejected() throws Exception {

        mockMvc.perform(post("/api/riders/{id}/location", riderId)
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"lat": 28.6139}
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void riderCannotUpdateAnotherRidersLocation() throws Exception {

        UUID anotherRiderId = UUID.randomUUID();

        mockMvc.perform(post("/api/riders/{id}/location", anotherRiderId)
                        .header("Authorization", "Bearer " + riderToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"lat": 28.6139, "lng": 77.2090}
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    void customerCannotUpdateRiderLocation() throws Exception {

        mockMvc.perform(post("/api/riders/{id}/location", riderId)
                        .header("Authorization", "Bearer " + customerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"lat": 28.6139, "lng": 77.2090}
                                """))
                .andExpect(status().isForbidden());
    }

    @Test
    void staleRiderIsConsideredOffline() {

        redisTemplate.opsForZSet().add(
                LAST_SEEN_KEY,
                riderId.toString(),
                System.currentTimeMillis() - 61_000
        );

        assertFalse(riderLocationService.isRiderOnline(riderId));
    }

    @Test
    void recentlyActiveRiderIsOnline() {

        redisTemplate.opsForZSet().add(
                LAST_SEEN_KEY,
                riderId.toString(),
                System.currentTimeMillis()
        );

        assertTrue(riderLocationService.isRiderOnline(riderId));
    }
}
