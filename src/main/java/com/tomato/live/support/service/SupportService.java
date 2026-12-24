
package com.tomato.live.support.service;

import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.tomato.live.order.service.OrderDetailsService;
import com.tomato.live.support.dto.SupportAskRequest;
import com.tomato.live.support.dto.SupportAskResponse;
import com.tomato.live.support.dto.SupportAskResponse.StatusHistoryItem;
import com.tomato.live.tracking.dto.TrackingSnapshotResponse;
import com.tomato.live.tracking.service.TrackingSnapshotService;
import com.tomato.live.user.entity.UserRole;

@Service
public class SupportService {

    private final JdbcTemplate jdbcTemplate;
    private final OrderDetailsService orderDetailsService;
    private final TrackingSnapshotService trackingSnapshotService;
    private final DelayClassifier delayClassifier;
    private final GeminiSupportClient geminiSupportClient;

    public SupportService(
            JdbcTemplate jdbcTemplate,
            OrderDetailsService orderDetailsService,
            TrackingSnapshotService trackingSnapshotService,
            DelayClassifier delayClassifier,
            GeminiSupportClient geminiSupportClient) {

        this.jdbcTemplate = jdbcTemplate;
        this.orderDetailsService = orderDetailsService;
        this.trackingSnapshotService = trackingSnapshotService;
        this.delayClassifier = delayClassifier;
        this.geminiSupportClient = geminiSupportClient;
    }

    @Transactional(readOnly = true)
    public SupportAskResponse ask(
            UUID customerId,
            UserRole role,
            SupportAskRequest request) {

        UUID orderId = request.orderId();

        // Verify ownership before accessing any order data.
        orderDetailsService.getOrder(orderId, customerId, role);

        Map<String, Object> order = jdbcTemplate.queryForMap(
                """
                SELECT id, rider_id, status, created_at,
                       ready_at, picked_up_at
                FROM orders
                WHERE id = ?
                """,
                orderId
        );

        String status = order.get("status").toString();

        UUID riderId = order.get("rider_id") == null
                ? null
                : (UUID) order.get("rider_id");

        TrackingSnapshotResponse tracking =
                trackingSnapshotService.getSnapshotForOrder(orderId);

        boolean riderAssigned = riderId != null;

        // An unassigned rider must never be reported as offline.
        boolean riderOnline = riderAssigned && tracking.riderOnline();

        List<StatusHistoryItem> history = jdbcTemplate.query(
                """
                SELECT from_status, to_status, changed_at
                FROM order_status_history
                WHERE order_id = ?
                ORDER BY changed_at ASC
                """,
                (rs, rowNum) -> new StatusHistoryItem(
                        rs.getString("from_status"),
                        rs.getString("to_status"),
                        toOffsetDateTime(rs.getObject("changed_at"))
                ),
                orderId
        );

        OffsetDateTime lastLocationAt = riderId == null
                ? null
                : jdbcTemplate.query(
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

        String delayReason = delayClassifier.classify(
                status,
                toOffsetDateTime(order.get("created_at")),
                toOffsetDateTime(order.get("ready_at")),
                toOffsetDateTime(order.get("picked_up_at")),
                lastLocationAt,
                riderAssigned,
                riderOnline
        );

        // Gemini generates natural language using real server-side tools.
        // Deterministic fallback is used if Gemini is unavailable.
        String answer = geminiSupportClient.generateAnswer(
                request.question(),
                orderId,
                customerId,
                role
        ).orElseGet(() -> buildFallbackAnswer(
                request.question(),
                status,
                delayReason,
                riderAssigned,
                riderOnline,
                tracking
        ));

        // Enforce important facts from the database.
        answer = enforceGroundedAnswer(
                answer,
                request.question(),
                status,
                delayReason,
                riderAssigned,
                riderOnline,
                tracking
        );

        return new SupportAskResponse(
                orderId,
                answer,
                status,
                delayReason,
                riderAssigned,
                riderOnline,
                riderAssigned ? tracking.riderLat() : null,
                riderAssigned ? tracking.riderLng() : null,
                riderAssigned ? tracking.etaMinutes() : null,
                history,
                OffsetDateTime.now(ZoneOffset.UTC)
        );
    }

    private String enforceGroundedAnswer(
            String answer,
            String question,
            String status,
            String delayReason,
            boolean riderAssigned,
            boolean riderOnline,
            TrackingSnapshotResponse tracking) {

        String normalizedAnswer = answer.toLowerCase();
        String normalizedQuestion = question.toLowerCase();

        boolean locationQuestion =
                normalizedQuestion.contains("where")
                || normalizedQuestion.contains("location")
                || normalizedQuestion.contains("track");

        boolean delayQuestion =
                normalizedQuestion.contains("late")
                || normalizedQuestion.contains("delay")
                || normalizedQuestion.contains("why");

        // Never allow an AI response to claim an unassigned rider is offline.
        if (!riderAssigned) {
            boolean misleadingOfflineClaim =
                    normalizedAnswer.contains("rider is offline")
                    || normalizedAnswer.contains("rider is currently offline")
                    || normalizedAnswer.contains("assigned rider is offline")
                    || normalizedAnswer.contains("rider's location is unavailable")
                    || normalizedAnswer.contains("rider location is unavailable");

            if (misleadingOfflineClaim || locationQuestion) {
                return buildFallbackAnswer(
                        question,
                        status,
                        delayReason,
                        false,
                        false,
                        tracking
                );
            }
        }

        // Never allow an AI response to invent a live rider location.
        if (riderAssigned
                && (tracking.riderLat() == null || tracking.riderLng() == null)
                && locationQuestion) {

            return buildFallbackAnswer(
                    question,
                    status,
                    delayReason,
                    true,
                    riderOnline,
                    tracking
            );
        }

        // Delay classification must come from the backend classifier.
        if (delayQuestion) {
            return buildFallbackAnswer(
                    question,
                    status,
                    delayReason,
                    riderAssigned,
                    riderOnline,
                    tracking
            );
        }

        return answer;
    }

    private String buildFallbackAnswer(
            String question,
            String status,
            String delayReason,
            boolean riderAssigned,
            boolean riderOnline,
            TrackingSnapshotResponse tracking) {

        String normalized = question.toLowerCase();

        if (normalized.contains("where")
                || normalized.contains("location")
                || normalized.contains("track")) {

            if ("DELIVERED".equals(status)) {
                return "Your order has been delivered.";
            }

            if ("CANCELLED".equals(status)) {
                return "Your order has been cancelled.";
            }

            if (!riderAssigned) {
                return "Your order status is " + status
                        + ". A rider has not been assigned yet.";
            }

            if (!riderOnline
                    || tracking.riderLat() == null
                    || tracking.riderLng() == null) {

                return "Your order status is " + status
                        + ". The assigned rider's latest location is currently unavailable.";
            }

            String eta = tracking.etaMinutes() == null
                    ? "unavailable"
                    : tracking.etaMinutes() + " minutes";

            return "Your order is " + status
                    + ". The rider's latest location is latitude "
                    + tracking.riderLat()
                    + ", longitude " + tracking.riderLng()
                    + ". Estimated arrival is approximately "
                    + eta + ".";
        }

        if (normalized.contains("late")
                || normalized.contains("delay")
                || normalized.contains("why")) {

            return switch (delayReason) {
                case "POSSIBLE_RESTAURANT_PREPARATION_DELAY" ->
                        "The timestamps suggest a possible restaurant preparation delay. This is not a confirmed cause.";

                case "RIDER_ASSIGNMENT_DELAY" ->
                        "Your order is ready, but rider assignment is taking longer than expected.";

                case "RIDER_LOCATION_UNAVAILABLE" ->
                        "A rider is assigned, but the latest rider location is unavailable.";

                case "RIDER_LOCATION_STALE" ->
                        "The latest rider location is older than expected.";

                case "DELIVERY_IN_PROGRESS" ->
                        "Your order has been picked up and is in delivery.";

                case "NO_DELAY_ORDER_DELIVERED" ->
                        "Your order has been delivered.";

                case "ORDER_CANCELLED" ->
                        "Your order has been cancelled.";

                default ->
                        "Current order data does not confirm a specific delay reason.";
            };
        }

        return "I can help with your order status, rider location, ETA and delay information.";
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
