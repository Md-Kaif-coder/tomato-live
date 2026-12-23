package com.tomato.live.dispatch.dto;

import java.util.UUID;

public record OfferSummary(
        UUID offer_id,
        UUID order_id
) {
}