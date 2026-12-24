
package com.tomato.live.rider.service;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import com.tomato.live.rider.dto.UpdateRiderLocationResponse;
import com.tomato.live.tracking.event.RiderLocationUpdatedEvent;

@Service
public class RiderLocationService {

    public static final String RIDER_GEO_KEY = "riders:locations";
    public static final String RIDER_LAST_SEEN_KEY = "riders:last-seen";

    private static final long OFFLINE_THRESHOLD_MS = 60_000;

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final ApplicationEventPublisher eventPublisher;

    public RiderLocationService(
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate,
            ApplicationEventPublisher eventPublisher) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public UpdateRiderLocationResponse updateLocation(
            UUID riderId,
            double lat,
            double lng) {

        OffsetDateTime now = OffsetDateTime.now();
        String riderKey = riderId.toString();

        int updated = jdbcTemplate.update(
                """
                UPDATE riders
                SET lat = ?,
                    lng = ?,
                    last_location_at = ?
                WHERE id = ?
                """,
                lat, lng, now, riderId);

        if (updated == 0) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Rider not found");
        }

        writeLocationToRedis(riderKey, lat, lng, now);
eventPublisher.publishEvent(
        new RiderLocationUpdatedEvent(riderId));

        return new UpdateRiderLocationResponse(
                riderId, lat, lng, true, now);
    }

    public void seedLocationAfterCommit(
            UUID riderId,
            double lat,
            double lng) {

        Runnable seed = () -> writeLocationToRedis(
                riderId.toString(), lat, lng, OffsetDateTime.now());

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            seed.run();
                        }
                    });
        } else {
            seed.run();
        }
    }

    private void writeLocationToRedis(
            String riderKey,
            double lat,
            double lng,
            OffsetDateTime timestamp) {

        redisTemplate.opsForGeo().add(
                RIDER_GEO_KEY, new Point(lng, lat), riderKey);

        redisTemplate.opsForZSet().add(
                RIDER_LAST_SEEN_KEY,
                riderKey,
                timestamp.toInstant().toEpochMilli());
    }

    public boolean isRiderOnline(UUID riderId) {
        Double lastSeen = redisTemplate.opsForZSet()
                .score(RIDER_LAST_SEEN_KEY, riderId.toString());

        if (lastSeen == null) {
            return false;
        }

        double ageMs = System.currentTimeMillis() - lastSeen;

        return ageMs >= 0 && ageMs <= OFFLINE_THRESHOLD_MS;
    }
}
