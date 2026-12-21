
package com.tomato.live.order.dto;

import java.util.UUID;

public record UpdateOrderStatusResponse(
        UUID id,
        String status
) {
}
