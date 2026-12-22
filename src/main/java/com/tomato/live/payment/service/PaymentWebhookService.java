
package com.tomato.live.payment.service;

import com.tomato.live.payment.dto.PaymentWebhookResponse;
import jakarta.transaction.Transactional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

@Service
public class PaymentWebhookService {

    private static final long MAX_TIMESTAMP_DIFFERENCE_SECONDS = 300;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final String webhookSecret;

    public PaymentWebhookService(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            @Value("${app.payment.webhook-secret}") String webhookSecret
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.webhookSecret = webhookSecret;
    }

    @Transactional
    public PaymentWebhookResponse processWebhook(
            byte[] rawBody,
            String signatureHeader
    ) {
        if (rawBody == null || rawBody.length == 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Request body is empty"
            );
        }

        verifySignature(rawBody, signatureHeader);

        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (Exception exception) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Invalid webhook JSON"
            );
        }

        if (root == null || !root.isObject()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Webhook body must be a JSON object"
            );
        }

        String eventId = requiredText(root, "id");
        String eventType = requiredText(root, "type");

        if (eventId.length() > 150) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Event id is too long"
            );
        }

        if (!"payment.succeeded".equals(eventType)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Unsupported event type"
            );
        }

        JsonNode data = root.path("data");
        if (!data.isObject()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Invalid webhook data"
            );
        }

        String orderIdText = requiredText(data, "order_id");

        UUID orderId;
        try {
            orderId = UUID.fromString(orderIdText);
        } catch (IllegalArgumentException exception) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Invalid order_id"
            );
        }

        JsonNode amountNode = data.path("amount");
        if (!amountNode.isNumber()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Invalid payment amount"
            );
        }

        BigDecimal amount = amountNode.decimalValue();
        if (amount.signum() < 0) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Payment amount cannot be negative"
            );
        }

        String payloadHash = sha256Hex(rawBody);

        int inserted = jdbcTemplate.update(
                """
                INSERT INTO webhook_events (event_id, event_type, payload_hash)
                VALUES (?, ?, ?)
                ON CONFLICT (event_id) DO NOTHING
                """,
                eventId, eventType, payloadHash
        );

        if (inserted == 0) {
            Map<String, Object> existingEvent = jdbcTemplate.queryForMap(
                    """
                    SELECT event_type, payload_hash
                    FROM webhook_events
                    WHERE event_id = ?
                    """,
                    eventId
            );

            String existingType = (String) existingEvent.get("event_type");
            String existingHash = (String) existingEvent.get("payload_hash");

            if (eventType.equals(existingType)
                    && payloadHash.equals(existingHash)) {
                return new PaymentWebhookResponse(true);
            }

            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Event id was already used with a different payload"
            );
        }

        Map<String, Object> order;
        try {
            order = jdbcTemplate.queryForMap(
                    """
                    SELECT total, payment_status
                    FROM orders
                    WHERE id = ?
                    FOR UPDATE
                    """,
                    orderId
            );
        } catch (org.springframework.dao.EmptyResultDataAccessException exception) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Order not found"
            );
        }

        BigDecimal orderTotal = (BigDecimal) order.get("total");
        String paymentStatus = (String) order.get("payment_status");

        if (orderTotal.compareTo(amount) != 0) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Payment amount does not match order total"
            );
        }

        if (!"PENDING".equals(paymentStatus)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Order is not awaiting payment"
            );
        }

        jdbcTemplate.update(
                """
                INSERT INTO payments
                    (id, order_id, provider_payment_id, amount, status)
                VALUES (?, ?, ?, ?, 'SUCCEEDED')
                """,
                UUID.randomUUID(), orderId, eventId, amount
        );

        int updated = jdbcTemplate.update(
                """
                UPDATE orders
                SET payment_status = 'PAID',
                    version = version + 1,
                    updated_at = NOW()
                WHERE id = ?
                  AND payment_status = 'PENDING'
                """,
                orderId
        );

        if (updated != 1) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Order payment could not be updated"
            );
        }

        return new PaymentWebhookResponse(false);
    }

    private void verifySignature(byte[] rawBody, String signatureHeader) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Missing webhook signature"
            );
        }

        String timestampText = null;
        String suppliedSignature = null;

        for (String part : signatureHeader.split(",")) {
            String value = part.trim();

            if (value.startsWith("t=")) {
                if (timestampText != null) {
                    throw invalidSignature();
                }
                timestampText = value.substring(2);
            } else if (value.startsWith("v1=")) {
                if (suppliedSignature != null) {
                    throw invalidSignature();
                }
                suppliedSignature = value.substring(3);
            } else {
                throw invalidSignature();
            }
        }

        if (timestampText == null || suppliedSignature == null
                || timestampText.isBlank() || suppliedSignature.isBlank()) {
            throw invalidSignature();
        }

        long timestamp;
        try {
            timestamp = Long.parseLong(timestampText);
        } catch (NumberFormatException exception) {
            throw invalidSignature();
        }

        long now = System.currentTimeMillis() / 1000;
        if (timestamp < now - MAX_TIMESTAMP_DIFFERENCE_SECONDS
                || timestamp > now + MAX_TIMESTAMP_DIFFERENCE_SECONDS) {
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED, "Webhook signature has expired"
            );
        }

        byte[] suppliedBytes;
        try {
            suppliedBytes = HexFormat.of().parseHex(suppliedSignature);
        } catch (IllegalArgumentException exception) {
            throw invalidSignature();
        }

        byte[] expectedBytes = hmacSha256(timestampText, rawBody);

        if (!MessageDigest.isEqual(expectedBytes, suppliedBytes)) {
            throw invalidSignature();
        }
    }

    private byte[] hmacSha256(String timestampText, byte[] rawBody) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            SecretKeySpec key = new SecretKeySpec(
                    webhookSecret.getBytes(StandardCharsets.UTF_8),
                    "HmacSHA256"
            );

            mac.init(key);
            mac.update(timestampText.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) '.');
            return mac.doFinal(rawBody);
        } catch (Exception exception) {
            throw new IllegalStateException(
                    "Unable to calculate webhook signature", exception
            );
        }
    }

    private String sha256Hex(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String requiredText(JsonNode node, String field) {
        JsonNode value = node.path(field);

        if (!value.isString() || value.asString().isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "Missing or invalid field: " + field
            );
        }

        return value.asString();
    }

    private ResponseStatusException invalidSignature() {
        return new ResponseStatusException(
                HttpStatus.UNAUTHORIZED, "Invalid webhook signature"
        );
    }
}
