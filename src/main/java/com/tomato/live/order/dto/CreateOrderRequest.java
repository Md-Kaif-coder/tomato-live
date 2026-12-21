
package com.tomato.live.order.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateOrderRequest(

    @NotNull
    @JsonProperty("restaurant_id")
    UUID restaurantId,

    @NotEmpty
    @Size(max = 50)
    @Valid
    List<ItemRequest> items,

    @NotNull
    @Min(-90)
    @Max(90)
    @JsonProperty("delivery_lat")
    Double deliveryLat,

    @NotNull
    @Min(-180)
    @Max(180)
    @JsonProperty("delivery_lng")
    Double deliveryLng

) {
    public record ItemRequest(

        @NotBlank
        @Size(max = 150)
        String name,

        @NotNull
        @Min(1)
        @Max(100)
        Integer quantity,

        @NotNull
        @DecimalMin("0.01")
        BigDecimal unit_price

    ) {}
}
