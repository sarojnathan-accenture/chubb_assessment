package com.acme.insurance.claims.api;

import com.acme.insurance.claims.service.ClaimService;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.slf4j.MDC;
import org.slf4j.MDC;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/staff/claims")
public class StaffClaimController {
    private final ClaimService claimService;

    public StaffClaimController(ClaimService claimService) {
        this.claimService = claimService;
    }

    @GetMapping
    List<ClaimResponse> queue(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "50") int limit,
            @AuthenticationPrincipal Jwt jwt) {
        return claimService.getStaffQueue(status, limit, jwt.getIssuer().toString(), jwt.getSubject());
    }

    @PostMapping("/{claimId}/assignment")
    void assignToSelf(
            @PathVariable UUID claimId,
            @Valid @RequestBody AssignmentRequest request,
            @AuthenticationPrincipal Jwt jwt) {
        claimService.assignToSelf(claimId, request.teamId(), jwt.getIssuer().toString(),
                jwt.getSubject(), UUID.fromString(MDC.get("correlationId")));
    }

    @PutMapping("/{claimId}/status")
    ClaimResponse transition(
            @PathVariable UUID claimId,
            @Valid @RequestBody StatusChange change,
            @AuthenticationPrincipal Jwt jwt) {
        return claimService.transition(
                claimId, change, jwt.getIssuer().toString(), jwt.getSubject(),
                UUID.fromString(MDC.get("correlationId")));
    }
}
