
package com.tomato.live.dispatch.controller;

import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import com.tomato.live.dispatch.dto.AcceptOfferResponse;
import com.tomato.live.dispatch.dto.RiderOffersResponse;
import com.tomato.live.dispatch.service.OfferService;

@RestController
@RequestMapping("/api/riders")
public class OfferController {

    private final OfferService offerService;

    public OfferController(OfferService offerService) {
        this.offerService = offerService;
    }

    @GetMapping("/{id}/offers")
    @PreAuthorize("hasRole('RIDER')")
    public ResponseEntity<RiderOffersResponse> getOffers(
            @PathVariable UUID id,
            @AuthenticationPrincipal Jwt jwt) {

        UUID authenticatedRiderId =
                UUID.fromString(jwt.getSubject());

        if (!authenticatedRiderId.equals(id)) {
            throw new AccessDeniedException(
                    "Riders can view only their own offers");
        }

        return ResponseEntity.ok(
                new RiderOffersResponse(
                        offerService.getPendingOffers(id)
                )
        );
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    @PreAuthorize("hasRole('RIDER')")
    public ResponseEntity<AcceptOfferResponse> acceptOffer(
            @PathVariable UUID id,
            @PathVariable UUID offerId,
            @AuthenticationPrincipal Jwt jwt) {

        UUID authenticatedRiderId =
                UUID.fromString(jwt.getSubject());

        if (!authenticatedRiderId.equals(id)) {
            throw new AccessDeniedException(
                    "Riders can accept only their own offers");
        }

        UUID orderId = offerService.acceptOffer(id, offerId);

        return ResponseEntity.ok(
                new AcceptOfferResponse(
                        offerId,
                        orderId,
                        "ACCEPTED"
                )
        );
    }
}
