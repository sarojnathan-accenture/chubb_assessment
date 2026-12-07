package com.acme.insurance.claims.api;

import java.time.Instant;
import java.util.UUID;

public record ClaimResponse(UUID claimId, String claimReference, String status, Instant reportedAt) {
}
