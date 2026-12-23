package com.tomato.live.rider.controller;

import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import com.tomato.live.rider.dto.UpdateRiderLocationRequest;
import com.tomato.live.rider.dto.UpdateRiderLocationResponse;
import com.tomato.live.rider.service.RiderLocationService;

@RestController
@RequestMapping("/api/riders")
public class RiderLocationController {

    private final RiderLocationService riderLocationService;

    public RiderLocationController(
            RiderLocationService riderLocationService) {
        this.riderLocationService = riderLocationService;
    }

    @PostMapping("/{id}/location")
    @PreAuthorize("hasRole('RIDER')")
    public ResponseEntity<UpdateRiderLocationResponse> updateLocation(
            @PathVariable UUID id,
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody UpdateRiderLocationRequest request) {

        UUID authenticatedRiderId =
                UUID.fromString(jwt.getSubject());

        if (!authenticatedRiderId.equals(id)) {
            throw new AccessDeniedException(
                    "Riders can update only their own location");
        }

        UpdateRiderLocationResponse response =
                riderLocationService.updateLocation(
                        id,
                        request.lat(),
                        request.lng()
                );

        return ResponseEntity.ok(response);
    }
}