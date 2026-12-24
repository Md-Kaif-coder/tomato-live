
package com.tomato.live.support.service;

import java.time.Duration;
import java.time.OffsetDateTime;

import org.springframework.stereotype.Component;

@Component
public class DelayClassifier {

    private static final long RESTAURANT_DELAY_MINUTES = 20;
    private static final long DISPATCH_DELAY_MINUTES = 5;
    private static final long RIDER_LOCATION_STALE_MINUTES = 2;

    public String classify(
            String status,
            OffsetDateTime createdAt,
            OffsetDateTime readyAt,
            OffsetDateTime pickedUpAt,
            OffsetDateTime lastLocationAt,
            boolean riderAssigned,
            boolean riderOnline) {

        OffsetDateTime now = OffsetDateTime.now();

        if ("CANCELLED".equals(status)) {
            return "ORDER_CANCELLED";
        }

        if ("DELIVERED".equals(status)) {
            return "NO_DELAY_ORDER_DELIVERED";
        }

        if ("PLACED".equals(status)
                || "ACCEPTED".equals(status)) {

            if (createdAt != null
                    && minutesBetween(createdAt, now)
                    >= RESTAURANT_DELAY_MINUTES) {
                return "POSSIBLE_RESTAURANT_PREPARATION_DELAY";
            }

            return "NO_CONFIRMED_DELAY";
        }

        if ("READY".equals(status)) {

            if (!riderAssigned && readyAt != null
                    && minutesBetween(readyAt, now)
                    >= DISPATCH_DELAY_MINUTES) {
                return "RIDER_ASSIGNMENT_DELAY";
            }

            if (riderAssigned && !riderOnline) {
                return "RIDER_LOCATION_UNAVAILABLE";
            }

            return "NO_CONFIRMED_DELAY";
        }

        if ("PICKED_UP".equals(status)) {

            if (!riderAssigned) {
                return "RIDER_ASSIGNMENT_DATA_INCONSISTENT";
            }

            if (!riderOnline) {
                return "RIDER_LOCATION_UNAVAILABLE";
            }

            if (lastLocationAt != null
                    && minutesBetween(lastLocationAt, now)
                    >= RIDER_LOCATION_STALE_MINUTES) {
                return "RIDER_LOCATION_STALE";
            }

            return "DELIVERY_IN_PROGRESS";
        }

        return "INSUFFICIENT_DATA";
    }

    private long minutesBetween(
            OffsetDateTime from,
            OffsetDateTime to) {

        if (from == null || to.isBefore(from)) {
            return 0;
        }

        return Duration.between(from, to).toMinutes();
    }
}
