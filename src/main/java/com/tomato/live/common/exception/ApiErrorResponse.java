
package com.tomato.live.common.exception;

import java.time.OffsetDateTime;
import java.util.Map;

public record ApiErrorResponse(
        ErrorDetail error,
        OffsetDateTime timestamp,
        String path
) {
    public record ErrorDetail(
            String code,
            String message,
            Map<String, String> details
    ) {}
}
