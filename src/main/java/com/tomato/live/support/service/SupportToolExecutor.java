
package com.tomato.live.support.service;

import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tomato.live.order.service.OrderDetailsService;
import com.tomato.live.tracking.dto.TrackingSnapshotResponse;
import com.tomato.live.tracking.service.TrackingSnapshotService;
import com.tomato.live.user.entity.UserRole;

@Service
public class SupportToolExecutor {

    private final JdbcTemplate jdbcTemplate;
    private final OrderDetailsService orderDetailsService;
    private final TrackingSnapshotService trackingSnapshotService;
    private final DelayClassifier delayClassifier;

    public SupportToolExecutor(
            JdbcTemplate jdbcTemplate,
            OrderDetailsService orderDetailsService,
            TrackingSnapshotService trackingSnapshotService,
            DelayClassifier delayClassifier) {

        this.jdbcTemplate = jdbcTemplate;
        this.orderDetailsService = orderDetailsService;
        this.trackingSnapshotService = trackingSnapshotService;
        this.delayClassifier = delayClassifier;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> execute(
            String toolName,
            UUID orderId,
            UUID customerId,
            UserRole role) {

        // Always authorize using the authenticated server-side identity.
        orderDetailsService.getOrder(orderId, customerId, role);

        return switch (toolName) {
            case "get_order" ->
                    getOrder(orderId);

            case "get_rider_location" ->
                    getRiderLocation(orderId);

            case "get_status_history" ->
                    getStatusHistory(orderId);

            case "classify_delay" ->
                    classifyDelay(orderId, customerId, role);

            default -> throw new IllegalArgumentException(
                    "Unsupported support tool: " + toolName);
        };
    }

    private Map<String, Object> getOrder(UUID orderId) {

        Map<String, Object> row = jdbcTemplate.queryForMap(
                """
                SELECT id, status, payment_status, total,
                       created_at, ready_at, picked_up_at, rider_id
                FROM orders
                WHERE id = ?
                """,
                orderId
        );

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderId", row.get("id"));
        result.put("status", row.get("status"));
        result.put("paymentStatus", row.get("payment_status"));
        result.put("total", row.get("total"));
        result.put("createdAt", timestamp(row.get("created_at")));
        result.put("readyAt", timestamp(row.get("ready_at")));
        result.put("pickedUpAt", timestamp(row.get("picked_up_at")));
        result.put("riderAssigned", row.get("rider_id") != null);

        return result;
    }

    private Map<String, Object> getRiderLocation(UUID orderId) {

        TrackingSnapshotResponse snapshot =
                trackingSnapshotService.getSnapshotForOrder(orderId);

        OffsetDateTime locationUpdatedAt = null;

        if (snapshot.riderId() != null) {
            locationUpdatedAt = jdbcTemplate.query(
                    """
                    SELECT last_location_at
                    FROM riders
                    WHERE id = ?
                    """,
                    rs -> rs.next()
                            ? toOffsetDateTime(rs.getObject(1))
                            : null,
                    snapshot.riderId()
            );
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderId", snapshot.orderId());
        result.put("riderId", snapshot.riderId());
        result.put("riderOnline", snapshot.riderOnline());
        result.put("latitude", snapshot.riderLat());
        result.put("longitude", snapshot.riderLng());
        result.put("etaMinutes", snapshot.etaMinutes());
        result.put("locationUpdatedAt", timestamp(locationUpdatedAt));

        return result;
    }

    private Map<String, Object> getStatusHistory(UUID orderId) {

        List<Map<String, Object>> history = jdbcTemplate.query(
                """
                SELECT from_status, to_status, changed_at
                FROM order_status_history
                WHERE order_id = ?
                ORDER BY changed_at ASC
                """,
                (rs, rowNum) -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("fromStatus", rs.getString("from_status"));
                    item.put("toStatus", rs.getString("to_status"));
                    item.put(
                            "changedAt",
                            timestamp(rs.getObject("changed_at"))
                    );
                    return item;
                },
                orderId
        );

        return Map.of(
                "orderId", orderId,
                "history", history
        );
    }

    @Transactional(readOnly = true)
    public Map<String, Object> classifyDelay(
            UUID orderId,
            UUID customerId,
            UserRole role) {

        orderDetailsService.getOrder(orderId, customerId, role);

        Map<String, Object> row = jdbcTemplate.queryForMap(
                """
                SELECT status, created_at, ready_at, picked_up_at, rider_id
                FROM orders
                WHERE id = ?
                """,
                orderId
        );

        UUID riderId = row.get("rider_id") == null
                ? null
                : (UUID) row.get("rider_id");

        TrackingSnapshotResponse snapshot =
                trackingSnapshotService.getSnapshotForOrder(orderId);

        OffsetDateTime lastLocationAt = null;

        if (riderId != null) {
            lastLocationAt = jdbcTemplate.query(
                    """
                    SELECT last_location_at
                    FROM riders
                    WHERE id = ?
                    """,
                    rs -> rs.next()
                            ? toOffsetDateTime(rs.getObject(1))
                            : null,
                    riderId
            );
        }

        String reason = delayClassifier.classify(
                row.get("status").toString(),
                toOffsetDateTime(row.get("created_at")),
                toOffsetDateTime(row.get("ready_at")),
                toOffsetDateTime(row.get("picked_up_at")),
                lastLocationAt,
                riderId != null,
                snapshot.riderOnline()
        );

        return Map.of(
                "orderId", orderId,
                "delayReason", reason,
                "riderAssigned", riderId != null,
                "riderOnline", snapshot.riderOnline()
        );
    }

    private Object timestamp(Object value) {

        if (value == null) {
            return null;
        }

        if (value instanceof OffsetDateTime dateTime) {
            return dateTime.toString();
        }

        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant()
                    .atOffset(ZoneOffset.UTC)
                    .toString();
        }

        return value.toString();
    }

    private OffsetDateTime toOffsetDateTime(Object value) {

        if (value == null) {
            return null;
        }

        if (value instanceof OffsetDateTime dateTime) {
            return dateTime;
        }

        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant()
                    .atOffset(ZoneOffset.UTC);
        }

        throw new IllegalStateException(
                "Unsupported timestamp type: "
                        + value.getClass().getName()
        );
    }
}