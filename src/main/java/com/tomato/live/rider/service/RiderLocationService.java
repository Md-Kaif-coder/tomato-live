
package com.tomato.live.rider.service;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.tomato.live.rider.dto.UpdateRiderLocationResponse;

@Service
public class RiderLocationService {

    private static final String RIDER_GEO_KEY = "riders:locations";
    private static final String RIDER_LAST_SEEN_KEY = "riders:last-seen";

    private static final long OFFLINE_THRESHOLD_MS = 60_000;

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;

    public RiderLocationService(
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
    }

    @Transactional
    public UpdateRiderLocationResponse updateLocation(
            UUID riderId,
            double lat,
            double lng) {

        OffsetDateTime now = OffsetDateTime.now();
        String riderKey = riderId.toString();

        int updated = jdbcTemplate.update("""
                UPDATE riders
                SET lat = ?,
                    lng = ?,
                    last_location_at = ?
                WHERE id = ?
                """,
                lat, lng, now, riderId);

        if (updated == 0) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "Rider not found");
        }

        redisTemplate.opsForGeo().add(
                RIDER_GEO_KEY,
                new Point(lng, lat),
                riderKey);

        redisTemplate.opsForZSet().add(
                RIDER_LAST_SEEN_KEY,
                riderKey,
                now.toInstant().toEpochMilli());

        return new UpdateRiderLocationResponse(
                riderId, lat, lng, true, now);
    }

    public boolean isRiderOnline(UUID riderId) {

        Double lastSeen = redisTemplate.opsForZSet()
                .score(RIDER_LAST_SEEN_KEY, riderId.toString());

        if (lastSeen == null) {
            return false;
        }

        long currentTime = System.currentTimeMillis();

        return currentTime - lastSeen <= OFFLINE_THRESHOLD_MS;
    }
}
