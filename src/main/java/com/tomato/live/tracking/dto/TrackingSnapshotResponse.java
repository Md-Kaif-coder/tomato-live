package com.tomato.live.tracking.dto;

import java.time.OffsetDateTime;
import java.util.UUID;

public record TrackingSnapshotResponse(
        UUID orderId,
        String status,
        UUID riderId,
        Double riderLat,
        Double riderLng,
        boolean riderOnline,
        Integer etaMinutes,
        OffsetDateTime updatedAt
) {
}