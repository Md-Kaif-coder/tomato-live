
package com.tomato.live.auth.dto;

import java.util.UUID;

public record AuthResponse(
    String token,
    String tokenType,
    long expiresIn,
    UUID userId,
    String name,
    String email,
    String role
) {}
