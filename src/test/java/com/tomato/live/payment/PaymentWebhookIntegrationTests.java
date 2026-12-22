


package com.tomato.live.payment;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.springframework.transaction.annotation.Propagation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import com.tomato.live.auth.service.AuthService;
import com.tomato.live.restaurant.entity.Restaurant;
import com.tomato.live.restaurant.repository.RestaurantRepository;
import com.tomato.live.user.entity.User;
import com.tomato.live.user.entity.UserRole;
import com.tomato.live.user.repository.UserRepository;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PaymentWebhookIntegrationTests {

    private static final String SECRET = "whsec_aiopen_r2_test";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RestaurantRepository restaurantRepository;

    @Autowired
    private AuthService authService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    private record TestData(UUID orderId) {}

    private TestData createOrder() throws Exception {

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
                """.formatted(restaurant.getId());

        String response = mockMvc.perform(post("/api/orders")
                        .header("Authorization",
                                "Bearer " + authService.generateAuthResponse(customer).token())
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        UUID orderId = UUID.fromString(
                tools.jackson.databind.json.JsonMapper.builder()
                        .build()
                        .readTree(response)
                        .get("id")
                        .asString()
        );

        return new TestData(orderId);
    }

    private String webhookBody(String eventId, UUID orderId, String amount) {
        return """
                {
                    "id": "%s",
                    "type": "payment.succeeded",
                    "data": {
                        "order_id": "%s",
                        "amount": %s
                    }
                }
                """.formatted(eventId, orderId, amount);
    }

    private String signature(String body, long timestamp) throws Exception {

        String signedContent = timestamp + "." + body;

        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(
                SECRET.getBytes(StandardCharsets.UTF_8),
                "HmacSHA256"
        ));

        byte[] hash = mac.doFinal(
                signedContent.getBytes(StandardCharsets.UTF_8)
        );

        return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(hash);
    }

    private void sendWebhook(
            String body,
            String signature,
            org.springframework.test.web.servlet.ResultMatcher expectedStatus
    ) throws Exception {

        mockMvc.perform(post("/api/payments/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Signature", signature)
                        .content(body))
                .andExpect(expectedStatus);
    }

    @Test
    void validWebhookShouldMarkOrderPaid() throws Exception {

        TestData data = createOrder();
        String eventId = "evt-" + UUID.randomUUID();
        String body = webhookBody(eventId, data.orderId(), "498.00");

        sendWebhook(
                body,
                signature(body, System.currentTimeMillis() / 1000),
                status().isOk()
        );

        assertEquals(
                "PAID",
                jdbcTemplate.queryForObject(
                        "SELECT payment_status FROM orders WHERE id = ?",
                        String.class,
                        data.orderId()
                )
        );

        assertEquals(
                1,
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM payments WHERE provider_payment_id = ?",
                        Integer.class,
                        eventId
                )
        );

        assertEquals(
                1,
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM webhook_events WHERE event_id = ?",
                        Integer.class,
                        eventId
                )
        );
    }

    @Test
    void duplicateWebhookShouldNotCreateAnotherPayment() throws Exception {

        TestData data = createOrder();
        String eventId = "evt-" + UUID.randomUUID();
        String body = webhookBody(eventId, data.orderId(), "498.00");
        String signature = signature(body, System.currentTimeMillis() / 1000);

        sendWebhook(body, signature, status().isOk());
        sendWebhook(body, signature, status().isOk());

        assertEquals(
                1,
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM payments WHERE provider_payment_id = ?",
                        Integer.class,
                        eventId
                )
        );

        assertEquals(
                1,
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM webhook_events WHERE event_id = ?",
                        Integer.class,
                        eventId
                )
        );
    }

    @Test
    void forgedSignatureShouldBeRejected() throws Exception {

        TestData data = createOrder();
        String body = webhookBody(
                "evt-" + UUID.randomUUID(),
                data.orderId(),
                "498.00"
        );

        sendWebhook(
                body,
                "t=" + (System.currentTimeMillis() / 1000) + ",v1=abcdef",
                status().isUnauthorized()
        );

        assertEquals(
                "PENDING",
                jdbcTemplate.queryForObject(
                        "SELECT payment_status FROM orders WHERE id = ?",
                        String.class,
                        data.orderId()
                )
        );
    }

    @Test
    void staleWebhookShouldBeRejected() throws Exception {

        TestData data = createOrder();
        String body = webhookBody(
                "evt-" + UUID.randomUUID(),
                data.orderId(),
                "498.00"
        );

        long oldTimestamp = System.currentTimeMillis() / 1000 - 600;

        sendWebhook(
                body,
                signature(body, oldTimestamp),
                status().isUnauthorized()
        );
    }

    @Test
    void wrongAmountShouldBeRejected() throws Exception {

        TestData data = createOrder();
        String body = webhookBody(
                "evt-" + UUID.randomUUID(),
                data.orderId(),
                "100.00"
        );

        sendWebhook(
                body,
                signature(body, System.currentTimeMillis() / 1000),
                status().isConflict()
        );

        assertEquals(
                "PENDING",
                jdbcTemplate.queryForObject(
                        "SELECT payment_status FROM orders WHERE id = ?",
                        String.class,
                        data.orderId()
                )
        );

        assertEquals(
                0,
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM payments WHERE order_id = ?",
                        Integer.class,
                        data.orderId()
                )
        );
    }

    @Test
    void sameEventIdWithDifferentPayloadShouldBeRejected() throws Exception {

        TestData data = createOrder();
        String eventId = "evt-" + UUID.randomUUID();

        String firstBody = webhookBody(eventId, data.orderId(), "498.00");
        String secondBody = webhookBody(eventId, data.orderId(), "499.00");

        sendWebhook(
                firstBody,
                signature(firstBody, System.currentTimeMillis() / 1000),
                status().isOk()
        );

        sendWebhook(
                secondBody,
                signature(secondBody, System.currentTimeMillis() / 1000),
                status().isConflict()
        );

        assertEquals(
                1,
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM payments WHERE provider_payment_id = ?",
                        Integer.class,
                        eventId
                )
        );
    }


        @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentDuplicateWebhooksShouldCreateOnlyOnePayment() throws Exception {

        TestData data = createOrder();
        String eventId = "evt-" + UUID.randomUUID();
        String body = webhookBody(eventId, data.orderId(), "498.00");
        String signature = signature(body, System.currentTimeMillis() / 1000);

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            java.util.concurrent.Callable<String> request = () -> {
                start.await();

                return mockMvc.perform(post("/api/payments/webhook")
                                .contentType(MediaType.APPLICATION_JSON)
                                .header("X-Signature", signature)
                                .content(body))
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
            };

            Future<String> first = executor.submit(request);
            Future<String> second = executor.submit(request);

            start.countDown();

            String firstResponse = first.get();
            String secondResponse = second.get();

            var mapper = tools.jackson.databind.json.JsonMapper.builder()
                    .build();

            boolean firstDuplicate =
                    mapper.readTree(firstResponse).get("duplicate").asBoolean();

            boolean secondDuplicate =
                    mapper.readTree(secondResponse).get("duplicate").asBoolean();

            assertTrue(firstDuplicate ^ secondDuplicate,
                    "Exactly one request should process the webhook; the other should be duplicate");

            assertEquals(
                    1,
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM payments WHERE provider_payment_id = ?",
                            Integer.class,
                            eventId
                    )
            );

            assertEquals(
                    1,
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM webhook_events WHERE event_id = ?",
                            Integer.class,
                            eventId
                    )
            );

        } finally {
            executor.shutdownNow();
        }
    }
}
