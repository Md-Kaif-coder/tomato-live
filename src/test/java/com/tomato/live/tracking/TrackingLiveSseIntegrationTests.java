
package com.tomato.live.tracking;

import static org.junit.jupiter.api.Assertions.*;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.tomato.live.auth.service.AuthService;
import com.tomato.live.restaurant.entity.Restaurant;
import com.tomato.live.restaurant.repository.RestaurantRepository;
import com.tomato.live.rider.entity.Rider;
import com.tomato.live.rider.repository.RiderRepository;
import com.tomato.live.user.entity.User;
import com.tomato.live.user.entity.UserRole;
import com.tomato.live.user.repository.UserRepository;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "app.dispatch.workers-enabled=false"
        }
)
class TrackingLiveSseIntegrationTests {

    @LocalServerPort
    private int port;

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
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private record TestActors(
            String customerToken,
            String riderToken,
            UUID riderId,
            UUID restaurantId
    ) {
    }

    private record SseEvent(
            String event,
            String data
    ) {
    }

    @Test
    void connectedCustomerShouldReceiveLiveRiderLocationEvent()
            throws Exception {

        // STEP 1: Create test actors.
        TestActors actors = createActors();

        // STEP 2: Create order through the actual API.
        UUID orderId = createOrder(
                actors.customerToken(),
                actors.restaurantId()
        );

        // STEP 3: Set initial rider location through actual API.
        updateRiderLocation(
                actors.riderId(),
                actors.riderToken(),
                28.6000,
                77.2000
        );

        // STEP 4: Prepare an assigned and paid READY order.
        int updated = jdbcTemplate.update(
                """
                UPDATE orders
                SET rider_id = ?,
                    status = 'READY',
                    payment_status = 'PAID'
                WHERE id = ?
                """,
                actors.riderId(),
                orderId
        );

        assertEquals(
                1,
                updated,
                "Test order could not be assigned to rider"
        );

        // STEP 5: Open actual HTTP SSE connection.
        HttpRequest trackingRequest = HttpRequest.newBuilder()
                .uri(URI.create(
                        baseUrl()
                                + "/api/orders/"
                                + orderId
                                + "/track"
                ))
                .timeout(Duration.ofSeconds(20))
                .header(
                        HttpHeaders.AUTHORIZATION,
                        "Bearer " + actors.customerToken()
                )
                .header(
                        HttpHeaders.ACCEPT,
                        MediaType.TEXT_EVENT_STREAM_VALUE
                )
                .GET()
                .build();

        HttpResponse<InputStream> trackingResponse =
                httpClient.send(
                        trackingRequest,
                        HttpResponse.BodyHandlers.ofInputStream()
                );

        assertEquals(
                200,
                trackingResponse.statusCode(),
                "SSE tracking endpoint did not return HTTP 200"
        );

        assertTrue(
                trackingResponse.headers()
                        .firstValue(HttpHeaders.CONTENT_TYPE)
                        .orElse("")
                        .contains(MediaType.TEXT_EVENT_STREAM_VALUE),
                "Response content type is not text/event-stream"
        );

        ExecutorService readerExecutor =
                Executors.newSingleThreadExecutor();

        try (
                InputStream stream = trackingResponse.body();
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(
                                stream,
                                StandardCharsets.UTF_8
                        )
                )
        ) {

            // STEP 6: Verify initial snapshot event.
            SseEvent snapshotEvent = readEvent(
                    reader,
                    readerExecutor
            );

            assertEquals(
                    "snapshot",
                    snapshotEvent.event(),
                    "Initial SSE event should be snapshot"
            );

            JsonNode snapshot =
                    objectMapper.readTree(snapshotEvent.data());

            assertEquals(
                    orderId.toString(),
                    snapshot.get("orderId").asString()
            );

            assertEquals(
                    actors.riderId().toString(),
                    snapshot.get("riderId").asString()
            );

            assertTrue(
                    snapshot.get("riderOnline").asBoolean(),
                    "Rider should be online in initial snapshot"
            );

            // STEP 7: Update location through the real rider API.
            updateRiderLocation(
                    actors.riderId(),
                    actors.riderToken(),
                    28.6050,
                    77.2150
            );

            // STEP 8: Verify location event on SAME SSE connection.
            SseEvent locationEvent = readEvent(
                    reader,
                    readerExecutor
            );

            assertEquals(
                    "location",
                    locationEvent.event(),
                    "SSE connection did not receive location event"
            );

            JsonNode location =
                    objectMapper.readTree(locationEvent.data());

            assertEquals(
                    orderId.toString(),
                    location.get("orderId").asString()
            );

            assertEquals(
                    actors.riderId().toString(),
                    location.get("riderId").asString()
            );

            assertEquals(
                    28.6050,
                    location.get("riderLat").asDouble(),
                    0.000001
            );

            assertEquals(
                    77.2150,
                    location.get("riderLng").asDouble(),
                    0.000001
            );

            assertTrue(
                    location.get("riderOnline").asBoolean()
            );

        } finally {
            readerExecutor.shutdownNow();
            readerExecutor.awaitTermination(2, TimeUnit.SECONDS);
        }
    }

    private TestActors createActors() {

        UUID customerId = UUID.randomUUID();
        UUID restaurantUserId = UUID.randomUUID();
        UUID riderId = UUID.randomUUID();

        User customer = createUser(
                customerId,
                UserRole.CUSTOMER
        );

        User restaurantUser = createUser(
                restaurantUserId,
                UserRole.RESTAURANT
        );

        User riderUser = createUser(
                riderId,
                UserRole.RIDER
        );

        userRepository.saveAndFlush(customer);
        userRepository.saveAndFlush(restaurantUser);
        userRepository.saveAndFlush(riderUser);

        Restaurant restaurant = new Restaurant(
                restaurantUserId,
                "Live SSE Test Restaurant",
                28.6100,
                77.2100
        );

        restaurantRepository.saveAndFlush(restaurant);

        Rider rider = new Rider(
                riderId,
                2,
                28.6000,
                77.2000
        );

        riderRepository.saveAndFlush(rider);

        String customerToken =
                authService.generateAuthResponse(customer).token();

        String riderToken =
                authService.generateAuthResponse(riderUser).token();

        return new TestActors(
                customerToken,
                riderToken,
                riderId,
                restaurant.getId()
        );
    }

    private User createUser(UUID id, UserRole role) {

        return new User(
                id,
                role.name().toLowerCase()
                        + "." + id + "@live-sse.test",
                passwordEncoder.encode("TestPass@123"),
                "Live SSE " + role.name(),
                role
        );
    }

    private UUID createOrder(
            String customerToken,
            UUID restaurantId
    ) throws Exception {

        Map<String, Object> orderBody = Map.of(
                "restaurant_id",
                restaurantId.toString(),

                "items",
                new Object[]{
                        Map.of(
                                "name", "Paneer Pizza",
                                "quantity", 1,
                                "unit_price", 200.0
                        )
                },

                "delivery_lat", 28.6200,
                "delivery_lng", 77.2200
        );

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl() + "/api/orders"))
                .header(
                        HttpHeaders.AUTHORIZATION,
                        "Bearer " + customerToken
                )
                .header(
                        HttpHeaders.CONTENT_TYPE,
                        MediaType.APPLICATION_JSON_VALUE
                )
                .header(
                        "Idempotency-Key",
                        UUID.randomUUID().toString()
                )
                .POST(
                        HttpRequest.BodyPublishers.ofString(
                                objectMapper.writeValueAsString(orderBody)
                        )
                )
                .build();

        HttpResponse<String> response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofString()
        );

        assertEquals(
                201,
                response.statusCode(),
                "Order creation failed: " + response.body()
        );

        JsonNode json = objectMapper.readTree(response.body());

        return UUID.fromString(
                json.get("id").asString()
        );
    }

    private void updateRiderLocation(
            UUID riderId,
            String riderToken,
            double lat,
            double lng
    ) throws Exception {

        Map<String, Double> body = Map.of(
                "lat", lat,
                "lng", lng
        );

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(
                        baseUrl()
                                + "/api/riders/"
                                + riderId
                                + "/location"
                ))
                .header(
                        HttpHeaders.AUTHORIZATION,
                        "Bearer " + riderToken
                )
                .header(
                        HttpHeaders.CONTENT_TYPE,
                        MediaType.APPLICATION_JSON_VALUE
                )
                .POST(
                        HttpRequest.BodyPublishers.ofString(
                                objectMapper.writeValueAsString(body)
                        )
                )
                .build();

        HttpResponse<String> response = httpClient.send(
                request,
                HttpResponse.BodyHandlers.ofString()
        );

        assertEquals(
                200,
                response.statusCode(),
                "Rider location update failed: " + response.body()
        );
    }

    private SseEvent readEvent(
            BufferedReader reader,
            ExecutorService executor
    ) throws Exception {

        Future<SseEvent> future = executor.submit(() -> {

            String eventName = null;
            StringBuilder data = new StringBuilder();

            String line;

            while ((line = reader.readLine()) != null) {

                if (line.isEmpty()) {

                    if (eventName != null) {
                        return new SseEvent(
                                eventName,
                                data.toString().trim()
                        );
                    }

                    continue;
                }

                if (line.startsWith("event:")) {

                    eventName = line.substring(6).trim();

                } else if (line.startsWith("data:")) {

                    if (!data.isEmpty()) {
                        data.append("\n");
                    }

                    data.append(line.substring(5).trim());
                }
            }

            throw new IllegalStateException(
                    "SSE connection closed before event arrived"
            );
        });

        return future.get(10, TimeUnit.SECONDS);
    }

    private String baseUrl() {
        return "http://localhost:" + port;
    }
}
