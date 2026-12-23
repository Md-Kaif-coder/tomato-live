package com.tomato.live.dispatch.dto;

import java.util.UUID;

public record AcceptOfferResponse(
        UUID offer_id,
        UUID order_id,
        String status
) {
}