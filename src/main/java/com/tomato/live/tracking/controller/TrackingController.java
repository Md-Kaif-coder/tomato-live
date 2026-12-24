
package com.tomato.live.tracking.controller;

import java.util.UUID;

import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.tomato.live.tracking.service.TrackingEmitterRegistry;
import com.tomato.live.tracking.service.TrackingSnapshotService;
import com.tomato.live.user.entity.UserRole;

@RestController
@RequestMapping("/api/orders")
public class TrackingController {

    private final TrackingSnapshotService trackingSnapshotService;
    private final TrackingEmitterRegistry emitterRegistry;

    public TrackingController(
            TrackingSnapshotService trackingSnapshotService,
            TrackingEmitterRegistry emitterRegistry) {
        this.trackingSnapshotService = trackingSnapshotService;
        this.emitterRegistry = emitterRegistry;
    }

    @GetMapping(
            value = "/{id}/track",
            produces = MediaType.TEXT_EVENT_STREAM_VALUE
    )
    @PreAuthorize("hasAnyRole('CUSTOMER','RESTAURANT','RIDER','ADMIN')")
    public SseEmitter trackOrder(
            @PathVariable UUID id,
            @AuthenticationPrincipal Jwt jwt) {

        UUID actorId = UUID.fromString(jwt.getSubject());
        UserRole role = UserRole.valueOf(jwt.getClaimAsString("role"));

        return emitterRegistry.registerWithSnapshot(
                id,
                () -> trackingSnapshotService.getSnapshot(id, actorId, role)
        );
    }
}
