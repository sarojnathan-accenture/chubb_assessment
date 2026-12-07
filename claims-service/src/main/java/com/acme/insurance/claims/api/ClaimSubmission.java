package com.acme.insurance.claims.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Email;
import java.time.Instant;

public record ClaimSubmission(
        @NotBlank @Size(max = 40) String productCode,
        @NotBlank @Size(max = 12) String jurisdictionCode,
        @NotNull @PastOrPresent Instant incidentAt,
        @NotBlank @Size(max = 20_000) String incidentDetails,
        @Size(max = 64) String policySystemCode,
        @Size(max = 128) String externalPolicyId,
        String policyNumber,
        @NotNull @Valid Claimant claimant) {

    public record Claimant(
            @NotBlank @Size(max = 256) String givenName,
            @NotBlank @Size(max = 256) String familyName,
            @NotBlank @Email @Size(max = 320) String email,
            @Size(max = 64) String phone,
            @Size(max = 2_000) String address) {
    }

    @jakarta.validation.constraints.AssertTrue(message = "policySystemCode is required when policyNumber is provided")
    public boolean isPolicyNumberSourceValid() {
        return policyNumber == null || policySystemCode != null;
    }
}
