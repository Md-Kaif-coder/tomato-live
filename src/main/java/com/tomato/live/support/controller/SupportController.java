
package com.tomato.live.support.controller;

import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.tomato.live.support.dto.SupportAskRequest;
import com.tomato.live.support.dto.SupportAskResponse;
import com.tomato.live.support.service.SupportService;
import com.tomato.live.user.entity.UserRole;

@RestController
@RequestMapping("/api/support")
public class SupportController {

    private final SupportService supportService;

    public SupportController(SupportService supportService) {
        this.supportService = supportService;
    }

    @PostMapping("/ask")
    @PreAuthorize("hasRole('CUSTOMER')")
    public ResponseEntity<SupportAskResponse> ask(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody SupportAskRequest request) {

        UUID customerId = UUID.fromString(jwt.getSubject());

        UserRole role = UserRole.valueOf(
                jwt.getClaimAsString("role")
        );

        return ResponseEntity.ok(
                supportService.ask(customerId, role, request)
        );
    }
}
