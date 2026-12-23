package com.tomato.live.rider.dto;

import java.time.OffsetDateTime;
import java.util.UUID;

public record UpdateRiderLocationResponse(
        UUID riderId,
        double lat,
        double lng,
        boolean online,
        OffsetDateTime lastLocationAt
) {
}