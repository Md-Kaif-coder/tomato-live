
package com.tomato.live.dispatch.service;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;

import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands.GeoLocation;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.tomato.live.rider.service.RiderLocationService;

@Service
public class DispatchService {

    private static final double SEARCH_RADIUS_KM = 5.0;
    private static final long OFFLINE_THRESHOLD_MS = 60_000;

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;

    public DispatchService(
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
    }

    @Transactional
    public UUID dispatchOrder(UUID orderId) {

        List<OrderDispatchData> orders = jdbcTemplate.query(
                """
                SELECT o.id, o.status, o.rider_id, r.lat, r.lng
                FROM orders o
                JOIN restaurants r ON r.id = o.restaurant_id
                WHERE o.id = ?
                FOR UPDATE OF o
                """,
                (rs, rowNum) -> new OrderDispatchData(
                        rs.getObject("id", UUID.class),
                        rs.getString("status"),
                        rs.getObject("rider_id", UUID.class),
                        rs.getDouble("lat"),
                        rs.getDouble("lng")
                ),
                orderId
        );

        if (orders.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Order not found");
        }

        OrderDispatchData order = orders.get(0);

        if (!"READY".equals(order.status()) || order.riderId() != null) {
            return null;
        }

        Integer liveOffers = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM dispatch_offers
                WHERE order_id = ?
                  AND status IN ('PENDING', 'ACCEPTED')
                """,
                Integer.class,
                orderId
        );

        if (liveOffers != null && liveOffers > 0) {
            return null;
        }

        GeoResults<GeoLocation<String>> geoResults =
                redisTemplate.opsForGeo().radius(
                        RiderLocationService.RIDER_GEO_KEY,
                        new Circle(
                                new Point(order.restaurantLng(), order.restaurantLat()),
                                new Distance(SEARCH_RADIUS_KM, Metrics.KILOMETERS)
                        )
                );

        if (geoResults == null || geoResults.getContent().isEmpty()) {
            return null;
        }

        List<GeoResult<GeoLocation<String>>> candidates =
                geoResults.getContent().stream()
                        .sorted(Comparator.comparingDouble(
                                result -> result.getDistance().getValue()))
                        .toList();

        long now = System.currentTimeMillis();

        for (GeoResult<GeoLocation<String>> candidate : candidates) {

            UUID riderId;

            try {
                riderId = UUID.fromString(
                        candidate.getContent().getName());
            } catch (IllegalArgumentException exception) {
                continue;
            }

            Double lastSeen = redisTemplate.opsForZSet()
                    .score(
                            RiderLocationService.RIDER_LAST_SEEN_KEY,
                            riderId.toString()
                    );

            if (lastSeen == null) {
    continue;
}

double ageMs = now - lastSeen;

if (ageMs < 0 || ageMs > OFFLINE_THRESHOLD_MS) {
    continue;
}

            Integer previouslyOffered = jdbcTemplate.queryForObject(
                    """
                    SELECT COUNT(*)
                    FROM dispatch_offers
                    WHERE order_id = ?
                      AND rider_id = ?
                    """,
                    Integer.class,
                    orderId,
                    riderId
            );

            if (previouslyOffered != null && previouslyOffered > 0) {
                continue;
            }

            int reserved = jdbcTemplate.update(
                    """
                    UPDATE riders
                    SET reserved_orders = reserved_orders + 1
                    WHERE id = ?
                      AND is_available = TRUE
                      AND active_orders + reserved_orders < capacity
                    """,
                    riderId
            );

            if (reserved != 1) {
                continue;
            }

            UUID offerId = UUID.randomUUID();

            jdbcTemplate.update(
                    """
                    INSERT INTO dispatch_offers
                        (id, order_id, rider_id, status,
                         created_at, expires_at)
                    VALUES (?, ?, ?, 'PENDING',
                            NOW(), NOW() + INTERVAL '30 seconds')
                    """,
                    offerId,
                    orderId,
                    riderId
            );

            return offerId;
        }

        return null;
    }

    private record OrderDispatchData(
            UUID id,
            String status,
            UUID riderId,
            double restaurantLat,
            double restaurantLng) {
    }
}
