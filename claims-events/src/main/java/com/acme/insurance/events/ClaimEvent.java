package com.acme.insurance.events;

import java.time.Instant;
import java.util.UUID;

public record ClaimEvent(
        int schemaVersion,
        UUID eventId,
        String eventType,
        UUID claimId,
        String claimReference,
        String status,
        UUID teamId,
        UUID assignedTo,
        UUID correlationId,
        Instant occurredAt) {
}
