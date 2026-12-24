
package com.tomato.live.support.dto;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record SupportAskResponse(
        UUID orderId,
        String answer,
        String orderStatus,
        String delayReason,
        boolean riderAssigned,
        boolean riderOnline,
        Double riderLat,
        Double riderLng,
        Integer etaMinutes,
        List<StatusHistoryItem> statusHistory,
        OffsetDateTime generatedAt
) {

    public record StatusHistoryItem(
            String fromStatus,
            String toStatus,
            OffsetDateTime changedAt
    ) {
    }
}
