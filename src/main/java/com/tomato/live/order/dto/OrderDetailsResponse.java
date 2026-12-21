
package com.tomato.live.order.dto;

import java.math.BigDecimal;
import java.util.UUID;

public record OrderDetailsResponse(
        UUID id,
        String status,
        BigDecimal total
) {
}
