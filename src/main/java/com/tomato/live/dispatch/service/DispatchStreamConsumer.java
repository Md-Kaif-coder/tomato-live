
package com.tomato.live.dispatch.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.annotation.PostConstruct;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.server.ResponseStatusException;

@Component
public class DispatchStreamConsumer {

    private static final int BATCH_SIZE = 10;
    private static final String INIT_EVENT = "__INIT__";

    private final String stream;
    private final String group;
    private final Duration pendingIdleTimeout;
    private final String consumerName =
            "dispatch-worker-" + UUID.randomUUID();

    private final StringRedisTemplate redisTemplate;
    private final DispatchService dispatchService;
    private final boolean workersEnabled;

    public DispatchStreamConsumer(
            StringRedisTemplate redisTemplate,
            DispatchService dispatchService,
            @Value("${app.dispatch.pending-idle-ms:30000}")
            long pendingIdleMs,
            @Value("${app.dispatch.stream:dispatch:orders}")
            String stream,
            @Value("${app.dispatch.group:dispatch-workers}")
            String group,
            @Value("${app.dispatch.workers-enabled:true}")
            boolean workersEnabled
    ) {
        this.redisTemplate = redisTemplate;
        this.dispatchService = dispatchService;
        this.pendingIdleTimeout = Duration.ofMillis(pendingIdleMs);
        this.stream = stream;
        this.group = group;
        this.workersEnabled = workersEnabled;
    }

    @PostConstruct
    public void initializeConsumerGroup() {

        RecordId initRecordId = null;

        if (!Boolean.TRUE.equals(redisTemplate.hasKey(stream))) {
            initRecordId = redisTemplate.opsForStream().add(
                    stream,
                    Map.of(
                            "outboxId", "0",
                            "orderId",
                            "00000000-0000-0000-0000-000000000000",
                            "eventType", INIT_EVENT
                    )
            );
        }

        try {
            redisTemplate.opsForStream().createGroup(
                    stream,
                    ReadOffset.from("0-0"),
                    group
            );
        } catch (RuntimeException exception) {
            if (!hasBusyGroupCause(exception)) {
                throw exception;
            }
        }

        /*
         * Acknowledge only the initialization marker.
         * Never acknowledge actual ORDER_READY messages here.
         */
        if (initRecordId != null) {
            redisTemplate.opsForStream().acknowledge(
                    stream,
                    group,
                    initRecordId
            );
        }
    }

    private boolean hasBusyGroupCause(Throwable exception) {

        Throwable current = exception;

        while (current != null) {
            String message = current.getMessage();

            if (message != null && message.contains("BUSYGROUP")) {
                return true;
            }

            current = current.getCause();
        }

        return false;
    }

    /*
     * Background worker.
     * Tests can disable scheduling without removing this bean.
     */
    @Scheduled(fixedDelayString = "${app.dispatch.consumer-poll-ms:500}")
    public void scheduledConsumeMessages() {

        if (workersEnabled) {
            consumeMessages();
        }
    }

    /*
     * Public method for deterministic integration testing.
     */
    public void consumeMessages() {

        recoverAbandonedMessages();

        List<MapRecord<String, Object, Object>> fresh =
                redisTemplate.opsForStream().read(
                        Consumer.from(group, consumerName),
                        org.springframework.data.redis.connection.stream
                                .StreamReadOptions.empty()
                                .count(BATCH_SIZE),
                        StreamOffset.create(
                                stream,
                                ReadOffset.lastConsumed()
                        )
                );

        processRecords(fresh);
    }

    /*
     * Recover messages left pending by crashed consumers.
     */
    private void recoverAbandonedMessages() {

        var pending = redisTemplate.opsForStream().pending(
                stream,
                group,
                Range.unbounded(),
                BATCH_SIZE,
                pendingIdleTimeout
        );

        if (pending == null || pending.isEmpty()) {
            return;
        }

        List<RecordId> recordIds = new ArrayList<>();

        pending.forEach(message ->
                recordIds.add(message.getId())
        );

        if (recordIds.isEmpty()) {
            return;
        }

        List<MapRecord<String, Object, Object>> claimed =
                redisTemplate.opsForStream().claim(
                        stream,
                        group,
                        consumerName,
                        pendingIdleTimeout,
                        recordIds.toArray(new RecordId[0])
                );

        processRecords(claimed);
    }

    private void processRecords(
            List<MapRecord<String, Object, Object>> records
    ) {

        if (records == null || records.isEmpty()) {
            return;
        }

        for (MapRecord<String, Object, Object> record : records) {

            Map<Object, Object> fields = record.getValue();

            try {

                String eventType =
                        String.valueOf(fields.get("eventType"));

                if (INIT_EVENT.equals(eventType)) {
                    acknowledge(record);
                    continue;
                }

                if (!"ORDER_READY".equals(eventType)) {

                    // Permanently invalid event.
                    acknowledge(record);

                    System.err.println(
                            "Acknowledged unknown dispatch event: "
                                    + eventType
                    );

                    continue;
                }

                Object orderIdValue = fields.get("orderId");

                if (orderIdValue == null) {
                    acknowledge(record);
                    continue;
                }

                UUID orderId = UUID.fromString(
                        String.valueOf(orderIdValue)
                );

                dispatchService.dispatchOrder(orderId);

                /*
                 * DispatchService is idempotent for an order.
                 * If no rider is available, retry scheduler
                 * can enqueue the order again.
                 */
                acknowledge(record);

            } catch (IllegalArgumentException exception) {

                // Invalid UUID or malformed permanent payload.
                acknowledge(record);

                System.err.println(
                        "Acknowledged invalid dispatch event. Message ID: "
                                + record.getId()
                                + ", Error: " + exception.getMessage()
                );

            } catch (ResponseStatusException exception) {

                /*
                 * A deleted/missing order is a permanent 404.
                 * Other HTTP errors remain pending for retry.
                 */
                if (exception.getStatusCode()
                        .equals(HttpStatus.NOT_FOUND)) {

                    acknowledge(record);

                    System.err.println(
                            "Acknowledged stale dispatch event. Message ID: "
                                    + record.getId()
                                    + ", Error: " + exception.getMessage()
                    );

                } else {
                    logProcessingFailure(record, exception);
                }

            } catch (Exception exception) {

                /*
                 * Transient errors remain pending.
                 * Another consumer can recover them later.
                 */
                logProcessingFailure(record, exception);
            }
        }
    }

    private void logProcessingFailure(
            MapRecord<String, Object, Object> record,
            Exception exception
    ) {

        System.err.println(
                "Dispatch processing failed. Message ID: "
                        + record.getId()
                        + ", Consumer: " + consumerName
                        + ", Error: " + exception.getMessage()
        );
    }

    private void acknowledge(
            MapRecord<String, Object, Object> record
    ) {

        redisTemplate.opsForStream().acknowledge(
                stream,
                group,
                record.getId()
        );
    }
}
