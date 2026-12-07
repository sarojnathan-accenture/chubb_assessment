package com.acme.insurance.claims.api;

import com.acme.insurance.claims.service.ClaimService;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/claims")
public class ClaimController {
    private final ClaimService claimService;

    public ClaimController(ClaimService claimService) {
        this.claimService = claimService;
    }

    @PostMapping
    ResponseEntity<ClaimResponse> submit(
            @Valid @RequestBody ClaimSubmission submission,
            @AuthenticationPrincipal Jwt jwt) {
        ClaimResponse claim = claimService.submit(
                submission, jwt.getIssuer().toString(), jwt.getSubject(), correlationId());
        return ResponseEntity.created(URI.create("/api/v1/claims/" + claim.claimId())).body(claim);
    }

    @GetMapping("/{claimId}")
    ClaimResponse get(@PathVariable UUID claimId, @AuthenticationPrincipal Jwt jwt) {
        return claimService.getForClaimant(claimId, jwt.getIssuer().toString(), jwt.getSubject());
    }

    private UUID correlationId() {
        return UUID.fromString(MDC.get("correlationId"));
    }
}
