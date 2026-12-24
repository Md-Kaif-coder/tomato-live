
package com.tomato.live.support.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.OffsetDateTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DelayClassifierTests {

    private DelayClassifier classifier;

    private OffsetDateTime now;

    @BeforeEach
    void setUp() {
        classifier = new DelayClassifier();
        now = OffsetDateTime.now();
    }

    @Test
    void shouldClassifyCancelledOrder() {
        assertEquals("ORDER_CANCELLED",
                classify("CANCELLED", null, null, null, null, false, false));
    }

    @Test
    void shouldClassifyDeliveredOrder() {
        assertEquals("NO_DELAY_ORDER_DELIVERED",
                classify("DELIVERED", null, null, null, null, true, true));
    }

    @Test
    void shouldDetectRestaurantPreparationDelay() {
        assertEquals("POSSIBLE_RESTAURANT_PREPARATION_DELAY",
                classify("PLACED", now.minusMinutes(25),
                        null, null, null, false, false));
    }

    @Test
    void shouldNotFlagRecentPlacedOrder() {
        assertEquals("NO_CONFIRMED_DELAY",
                classify("PLACED", now.minusMinutes(5),
                        null, null, null, false, false));
    }

    @Test
    void shouldDetectRiderAssignmentDelay() {
        assertEquals("RIDER_ASSIGNMENT_DELAY",
                classify("READY", now, now.minusMinutes(8),
                        null, null, false, false));
    }

    @Test
    void shouldDetectUnavailableRiderLocation() {
        assertEquals("RIDER_LOCATION_UNAVAILABLE",
                classify("READY", now, now,
                        null, null, true, false));
    }

    @Test
    void shouldNotFlagRecentlyReadyOrder() {
        assertEquals("NO_CONFIRMED_DELAY",
                classify("READY", now, now.minusMinutes(2),
                        null, null, false, false));
    }

    @Test
    void shouldDetectInconsistentPickedUpOrder() {
        assertEquals("RIDER_ASSIGNMENT_DATA_INCONSISTENT",
                classify("PICKED_UP", now, now,
                        now, null, false, false));
    }

    @Test
    void shouldDetectPickedUpOrderWithOfflineRider() {
        assertEquals("RIDER_LOCATION_UNAVAILABLE",
                classify("PICKED_UP", now, now,
                        now, null, true, false));
    }

    @Test
    void shouldDetectStaleRiderLocation() {
        assertEquals("RIDER_LOCATION_STALE",
                classify("PICKED_UP", now, now,
                        now, now.minusMinutes(5), true, true));
    }

    @Test
    void shouldClassifyDeliveryInProgress() {
        assertEquals("DELIVERY_IN_PROGRESS",
                classify("PICKED_UP", now, now,
                        now, now.minusSeconds(30), true, true));
    }

    @Test
    void shouldReturnInsufficientDataForUnknownStatus() {
        assertEquals("INSUFFICIENT_DATA",
                classify("UNKNOWN", now, null,
                        null, null, false, false));
    }

    private String classify(
            String status,
            OffsetDateTime createdAt,
            OffsetDateTime readyAt,
            OffsetDateTime pickedUpAt,
            OffsetDateTime lastLocationAt,
            boolean riderAssigned,
            boolean riderOnline) {

        return classifier.classify(
                status,
                createdAt,
                readyAt,
                pickedUpAt,
                lastLocationAt,
                riderAssigned,
                riderOnline
        );
    }
}
