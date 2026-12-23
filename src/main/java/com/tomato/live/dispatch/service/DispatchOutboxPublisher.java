
package com.tomato.live.dispatch.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class DispatchOutboxPublisher {

    public static final String DISPATCH_STREAM = "dispatch:orders";

    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final String dispatchStream;
    private final boolean workersEnabled;

    public DispatchOutboxPublisher(
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate,
            @Value("${app.dispatch.stream:dispatch:orders}")
            String dispatchStream,
            @Value("${app.dispatch.workers-enabled:true}")
            boolean workersEnabled
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        this.dispatchStream = dispatchStream;
        this.workersEnabled = workersEnabled;
    }

    /*
     * Background execution is disabled in deterministic integration tests.
     * Bean remains available for manual invocation.
     */
    @Scheduled(fixedDelayString = "${app.dispatch.outbox-poll-ms:1000}")
    public void scheduledPublishPendingEvents() {
        if (workersEnabled) {
            publishPendingEvents();
        }
    }

    /*
     * Publishes pending outbox events to Redis Stream.
     * Transaction remains open while rows are locked.
     */
    @Transactional
    public void publishPendingEvents() {

        List<OutboxEvent> events = jdbcTemplate.query(
                """
                SELECT id, order_id, event_type
                FROM dispatch_outbox
                WHERE status = 'PENDING'
                  AND available_at <= NOW()
                ORDER BY id
                LIMIT 50
                FOR UPDATE SKIP LOCKED
                """,
                (rs, rowNum) -> new OutboxEvent(
                        rs.getLong("id"),
                        rs.getObject("order_id", UUID.class),
                        rs.getString("event_type")
                )
        );

        for (OutboxEvent event : events) {

            Map<String, String> fields = Map.of(
                    "outboxId", String.valueOf(event.id()),
                    "orderId", event.orderId().toString(),
                    "eventType", event.eventType()
            );

            MapRecord<String, String, String> record =
                    MapRecord.create(dispatchStream, fields);

            RecordId recordId = redisTemplate.opsForStream().add(record);

            if (recordId == null) {
                throw new IllegalStateException(
                        "Redis did not acknowledge dispatch event "
                                + event.id()
                );
            }

            int updated = jdbcTemplate.update(
                    """
                    UPDATE dispatch_outbox
                    SET status = 'PUBLISHED',
                        published_at = NOW(),
                        attempts = attempts + 1,
                        last_error = NULL
                    WHERE id = ?
                      AND status = 'PENDING'
                    """,
                    event.id()
            );

            if (updated != 1) {
                throw new IllegalStateException(
                        "Could not mark outbox event as published: "
                                + event.id()
                );
            }
        }
    }

    private record OutboxEvent(
            long id,
            UUID orderId,
            String eventType
    ) {
    }
}
