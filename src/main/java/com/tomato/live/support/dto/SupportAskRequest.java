
package com.tomato.live.support.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SupportAskRequest(

        @NotNull
        UUID orderId,

        @NotBlank
        @Size(max = 1000)
        String question

) {
}
