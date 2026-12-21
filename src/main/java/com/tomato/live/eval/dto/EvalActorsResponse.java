
package com.tomato.live.eval.dto;

import java.util.List;
import java.util.UUID;

public record EvalActorsResponse(
    List<RiderActor> riders,
    List<RestaurantActor> restaurants,
    List<CustomerActor> customers
) {
    public record RiderActor(
        UUID id,
        String token,
        int capacity
    ) {}

    public record RestaurantActor(
        UUID id,
        String token
    ) {}

    public record CustomerActor(
        UUID id,
        String token
    ) {}
}
