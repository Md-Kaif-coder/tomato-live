
package com.tomato.live.eval.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

public record EvalActorsRequest(

    @NotNull
    @Min(0)
    @Max(1000)
    Integer riders,

    @NotNull
    @Min(0)
    @Max(1000)
    Integer restaurants,

    @NotNull
    @Min(0)
    @Max(1000)
    Integer customers,

    @NotNull
    @Valid
    Near near,

    @NotNull
    @Min(1)
    Integer rider_capacity

) {
    public record Near(
        @NotNull
        @Min(-90)
        @Max(90)
        Double lat,

        @NotNull
        @Min(-180)
        @Max(180)
        Double lng
    ) {}
}
